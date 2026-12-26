using MudReimagined.Features.World.Navigation;
using MudReimagined.Protocol;
using Xunit;

namespace MudReimagined.Client.Tests.Features.World.Navigation;

public sealed class AutoNavigatorTests
{
    private sealed class FakeClock
    {
        public DateTimeOffset Now { get; set; } = new(2026, 1, 1, 12, 0, 0, TimeSpan.Zero);

        public void AdvanceSeconds(double seconds) => Now = Now.AddSeconds(seconds);
    }

    private static GlobalMapResponse BuildSampleGlobalMap()
    {
        // Graph layout:
        //   1/1 --E--> 1/2 --E--> 1/3 (short route: 2 steps)
        //    |                     ^
        //    S                     N
        //    v                     |
        //   1/4 --E--> 1/5 --E--> 1/6 (longer detour: 4 steps)
        //
        //   1/3 --PORTAL--> 2/1 (cross-map teleport link)
        //   1/1 --NW(hidden)--> 1/99 (secret room)
        //   99/1 (isolated unreachable room)
        var response = new GlobalMapResponse { MapFilter = 0, TotalRooms = 9, TotalEdges = 12 };

        response.Rooms.Add(new MapRoomPoiProto { RoomId = "1/1", MapNumber = 1, RoomNumber = 1, Name = "Town Square", Biome = "town", GridX = 0, GridZ = 0 });
        response.Rooms.Add(new MapRoomPoiProto { RoomId = "1/2", MapNumber = 1, RoomNumber = 2, Name = "East Road", Biome = "road", GridX = 1, GridZ = 0 });
        response.Rooms.Add(new MapRoomPoiProto { RoomId = "1/3", MapNumber = 1, RoomNumber = 3, Name = "East Gate", Biome = "road", GridX = 2, GridZ = 0 });
        response.Rooms.Add(new MapRoomPoiProto { RoomId = "1/4", MapNumber = 1, RoomNumber = 4, Name = "South Alley", Biome = "town", GridX = 0, GridZ = 1 });
        response.Rooms.Add(new MapRoomPoiProto { RoomId = "1/5", MapNumber = 1, RoomNumber = 5, Name = "Market Row", Biome = "town", GridX = 1, GridZ = 1, IsShop = true });
        response.Rooms.Add(new MapRoomPoiProto { RoomId = "1/6", MapNumber = 1, RoomNumber = 6, Name = "Guard Post", Biome = "town", GridX = 2, GridZ = 1 });
        response.Rooms.Add(new MapRoomPoiProto { RoomId = "2/1", MapNumber = 2, RoomNumber = 1, Name = "Darkwood Entry", Biome = "darkwood", GridX = 10, GridZ = 0 });
        response.Rooms.Add(new MapRoomPoiProto { RoomId = "1/99", MapNumber = 1, RoomNumber = 99, Name = "Secret Vault", Biome = "temple", GridX = -1, GridZ = -1 });
        response.Rooms.Add(new MapRoomPoiProto { RoomId = "99/1", MapNumber = 99, RoomNumber = 1, Name = "Isolated Isle", Biome = "ocean", GridX = 50, GridZ = 50 });

        void AddBi(string a, string dirAB, string b, string dirBA)
        {
            response.Edges.Add(new MapEdgeProto { FromRoomId = a, ToRoomId = b, Direction = dirAB });
            response.Edges.Add(new MapEdgeProto { FromRoomId = b, ToRoomId = a, Direction = dirBA });
        }

        AddBi("1/1", "E", "1/2", "W");
        AddBi("1/2", "E", "1/3", "W");
        AddBi("1/1", "S", "1/4", "N");
        AddBi("1/4", "E", "1/5", "W");
        AddBi("1/5", "E", "1/6", "W");
        AddBi("1/6", "N", "1/3", "S");

        response.Edges.Add(new MapEdgeProto
        {
            FromRoomId = "1/3",
            ToRoomId = "2/1",
            Direction = "E",
            IsTeleportLink = true,
            IsCrossMap = true,
        });
        response.Edges.Add(new MapEdgeProto
        {
            FromRoomId = "1/1",
            ToRoomId = "1/99",
            Direction = "NW",
            IsHidden = true,
        });

        return response;
    }

    [Fact]
    public void FindPath_ComputesShortestBfsRouteOverLongerDetour()
    {
        var nav = new AutoNavigator();
        nav.SyncFromGlobalMap(BuildSampleGlobalMap());

        var path = nav.FindPath("1/1", "1/3");

        Assert.Equal(2, path.Count);
        Assert.Equal(new NavStep("E", "1/2"), path[0]);
        Assert.Equal(new NavStep("E", "1/3"), path[1]);
    }

    [Fact]
    public void FindPath_ReturnsEmptyAndFalseForUnreachableOrUnknownRooms()
    {
        var nav = new AutoNavigator();
        nav.SyncFromGlobalMap(BuildSampleGlobalMap());

        Assert.False(nav.TryFindPath("1/1", "99/1", out var unreachablePath));
        Assert.Empty(unreachablePath);

        Assert.False(nav.TryFindPath("1/1", "555/999", out var unknownPath));
        Assert.Empty(unknownPath);

        // Secret exit is ignored unless allowHidden is true
        Assert.Empty(nav.FindPath("1/1", "1/99", allowHidden: false));
        var secretPath = nav.FindPath("1/1", "1/99", allowHidden: true);
        Assert.Single(secretPath);
        Assert.Equal(new NavStep("NW", "1/99"), secretPath[0]);
    }

    [Fact]
    public void SyncFromSnapshot_PopulatesVisibleRoomsAndSkipsRoadblockedExits()
    {
        var snapshot = new WorldSnapshotPayload { CurrentRoomId = "1/10" };
        var r10 = new RoomNodeProto { RoomId = "1/10", Name = "Gate", MapNumber = 1, Biome = "town" };
        r10.Exits.Add(new RoomExitProto { Direction = "N", TargetRoomId = "1/11", TargetMapNumber = 1 });
        r10.Exits.Add(new RoomExitProto { Direction = "S", TargetRoomId = "1/12", TargetMapNumber = 1, IsRoadblocked = true });

        var r11 = new RoomNodeProto { RoomId = "1/11", Name = "Courtyard", MapNumber = 1, Biome = "town" };
        r11.Exits.Add(new RoomExitProto { Direction = "E", TargetRoomId = "1/13", TargetMapNumber = 1 });

        snapshot.VisibleRooms.Add(r10);
        snapshot.VisibleRooms.Add(r11);

        var nav = new AutoNavigator();
        nav.SyncFromSnapshot(snapshot);

        var path = nav.FindPath("1/10", "1/13");
        Assert.Equal(2, path.Count);
        Assert.Equal("N", path[0].Direction);
        Assert.Equal("E", path[1].Direction);

        // Roadblocked exit must not be routable
        Assert.Empty(nav.FindPath("1/10", "1/12"));
    }

    [Fact]
    public void StepNext_ProgressesStepByStepRespectingCooldownAndCompletesAtTarget()
    {
        var clock = new FakeClock();
        var nav = new AutoNavigator(
            moveCooldown: TimeSpan.FromSeconds(0.5),
            minSafeHpPercent: 30.0,
            clock: () => clock.Now);
        nav.SyncFromGlobalMap(BuildSampleGlobalMap());

        nav.StartNavigateTo("1/3");
        Assert.Equal(AutoNavMode.NavigateToRoom, nav.Mode);
        Assert.Equal(AutoNavState.Running, nav.State);

        // Step 1: 1/1 -> 1/2 ("E")
        Assert.Equal("E", nav.StepNext("1/1", inCombat: false, hpPercent: 100.0));

        // Cooldown not yet elapsed -> must wait
        clock.AdvanceSeconds(0.2);
        Assert.Null(nav.StepNext("1/2", inCombat: false, hpPercent: 100.0));

        // Cooldown elapsed -> Step 2: 1/2 -> 1/3 ("E")
        clock.AdvanceSeconds(0.35);
        Assert.Equal("E", nav.StepNext("1/2", inCombat: false, hpPercent: 100.0));

        // Arrived at 1/3 -> Completed
        clock.AdvanceSeconds(0.6);
        Assert.Null(nav.StepNext("1/3", inCombat: false, hpPercent: 100.0));
        Assert.Equal(AutoNavState.Completed, nav.State);
        Assert.Equal(AutoNavMode.Idle, nav.Mode);
    }

    [Fact]
    public void StepNext_AutoPausesOnCombatAndLowHpAndAutoResumesWhenSafe()
    {
        var clock = new FakeClock();
        var nav = new AutoNavigator(
            moveCooldown: TimeSpan.FromSeconds(0.5),
            minSafeHpPercent: 35.0,
            clock: () => clock.Now);
        nav.SyncFromGlobalMap(BuildSampleGlobalMap());

        nav.StartNavigateTo("1/3");
        Assert.Equal("E", nav.StepNext("1/1", inCombat: false, hpPercent: 90.0));

        // Enter combat at 1/2 -> auto-pause
        clock.AdvanceSeconds(1.0);
        Assert.Null(nav.StepNext("1/2", inCombat: true, hpPercent: 80.0));
        Assert.Equal(AutoNavState.PausedForCombat, nav.State);
        Assert.True(nav.IsPaused);

        // Combat ends but HP is below safety threshold (35%) -> stay paused for low HP
        clock.AdvanceSeconds(1.0);
        Assert.Null(nav.StepNext("1/2", inCombat: false, hpPercent: 25.0));
        Assert.Equal(AutoNavState.PausedForLowHp, nav.State);

        // HP recovers to 50% -> automatically resumes and steps to 1/3
        clock.AdvanceSeconds(1.0);
        Assert.Equal("E", nav.StepNext("1/2", inCombat: false, hpPercent: 50.0));
        Assert.Equal(AutoNavState.Running, nav.State);
    }

    [Fact]
    public void StartLoop_WrapsAroundWaypointsContinuously()
    {
        var clock = new FakeClock();
        var nav = new AutoNavigator(
            moveCooldown: TimeSpan.FromSeconds(0.5),
            minSafeHpPercent: 30.0,
            clock: () => clock.Now);
        nav.SyncFromGlobalMap(BuildSampleGlobalMap());

        // Circular / back-and-forth loop between 1/1 and 1/3
        nav.StartLoop(new List<string> { "1/1", "1/3" });
        Assert.Equal(AutoNavMode.GrindLoop, nav.Mode);

        // Already at 1/1 -> immediately targets 1/3 (E -> 1/2, E -> 1/3)
        Assert.Equal("E", nav.StepNext("1/1", inCombat: false, hpPercent: 100.0));
        Assert.Equal("1/3", nav.TargetRoomId);

        clock.AdvanceSeconds(0.6);
        Assert.Equal("E", nav.StepNext("1/2", inCombat: false, hpPercent: 100.0));

        // Arrives at 1/3 -> wraps around to waypoint 0 (1/1): W -> 1/2, W -> 1/1
        clock.AdvanceSeconds(0.6);
        Assert.Equal("W", nav.StepNext("1/3", inCombat: false, hpPercent: 100.0));
        Assert.Equal("1/1", nav.TargetRoomId);
        Assert.Equal(0, nav.CurrentWaypointIndex);

        clock.AdvanceSeconds(0.6);
        Assert.Equal("W", nav.StepNext("1/2", inCombat: false, hpPercent: 100.0));

        // Arrives back at 1/1 -> wraps again to waypoint 1 (1/3)
        clock.AdvanceSeconds(0.6);
        Assert.Equal("E", nav.StepNext("1/1", inCombat: false, hpPercent: 100.0));
        Assert.Equal("1/3", nav.TargetRoomId);
        Assert.Equal(1, nav.CurrentWaypointIndex);
    }

    [Fact]
    public void PauseResumeAndStop_ControlNavigatorLifecycleCleanly()
    {
        var clock = new FakeClock();
        var nav = new AutoNavigator(
            moveCooldown: TimeSpan.FromSeconds(0.5),
            minSafeHpPercent: 30.0,
            clock: () => clock.Now);
        nav.SyncFromGlobalMap(BuildSampleGlobalMap());

        nav.StartNavigateTo("1/3");
        Assert.Equal("E", nav.StepNext("1/1", inCombat: false, hpPercent: 100.0));

        // Manual pause blocks StepNext even when safe and off cooldown
        nav.Pause();
        Assert.Equal(AutoNavState.PausedByUser, nav.State);
        clock.AdvanceSeconds(1.0);
        Assert.Null(nav.StepNext("1/2", inCombat: false, hpPercent: 100.0));
        Assert.Equal(AutoNavState.PausedByUser, nav.State);

        // Resume allows stepping again
        nav.Resume();
        Assert.Equal(AutoNavState.Running, nav.State);
        Assert.Equal("E", nav.StepNext("1/2", inCombat: false, hpPercent: 100.0));

        // Stop resets everything to Idle
        nav.Stop();
        Assert.Equal(AutoNavState.Idle, nav.State);
        Assert.Equal(AutoNavMode.Idle, nav.Mode);
        Assert.Null(nav.TargetRoomId);
        clock.AdvanceSeconds(1.0);
        Assert.Null(nav.StepNext("1/2", inCombat: false, hpPercent: 100.0));
    }

    [Fact]
    public void StepNext_TransitionsToBlockedWhenTargetIsUnreachable()
    {
        var clock = new FakeClock();
        var nav = new AutoNavigator(clock: () => clock.Now);
        nav.SyncFromGlobalMap(BuildSampleGlobalMap());

        nav.StartNavigateTo("99/1");
        Assert.Null(nav.StepNext("1/1", inCombat: false, hpPercent: 100.0));
        Assert.Equal(AutoNavState.Blocked, nav.State);
    }
}
