using MudReimagined.Features.UI;
using Xunit;

namespace MudReimagined.Client.Tests.Features.UI;

public sealed class RealmCharacterTabBarLogicTests
{
    [Fact]
    public void UpsertSameRealm_GroupsCharactersUnderSingleRealmTab()
    {
        var logic = new RealmCharacterTabBarLogic();

        logic.UpsertSession(new CharacterTabSession
        {
            CharacterKey = "Kael",
            Name = "Kael",
            RealmId = 1,
            RealmName = "Valoria",
            Level = 14,
            CurrentHp = 160,
            MaxHp = 200,
            CurrentMp = 36,
            MaxMp = 60,
        });

        logic.UpsertSession(new CharacterTabSession
        {
            CharacterKey = "Mira",
            Name = "Mira",
            RealmId = 1,
            RealmName = "valoria", // case-insensitive grouping
            Level = 16,
            CurrentHp = 105,
            MaxHp = 110,
            CurrentMp = 158,
            MaxMp = 180,
        });

        var groups = logic.GetRealmGroups();
        Assert.Single(groups);
        Assert.Equal("Valoria", groups[0].RealmName);
        Assert.Equal(2, groups[0].Characters.Count);
        Assert.Equal("Mira", logic.ActiveCharacterKey);
        Assert.Equal(2, logic.GetActiveRealmCharacters().Count);
    }

    [Fact]
    public void UpsertDifferentRealm_DropsIntoSeparateRealmGroup()
    {
        var logic = new RealmCharacterTabBarLogic();

        logic.UpsertSession(new CharacterTabSession
        {
            CharacterKey = "Kael",
            Name = "Kael",
            RealmId = 1,
            RealmName = "Valoria",
        });

        logic.UpsertSession(new CharacterTabSession
        {
            CharacterKey = "Lyra",
            Name = "Lyra",
            RealmId = 2,
            RealmName = "Eldergrove",
        });

        var groups = logic.GetRealmGroups();
        Assert.Equal(2, groups.Count);
        Assert.Equal("Valoria", groups[0].RealmName);
        Assert.Single(groups[0].Characters);
        Assert.Equal("Eldergrove", groups[1].RealmName);
        Assert.Single(groups[1].Characters);
        Assert.Equal("Eldergrove", logic.ActiveRealmName);
        Assert.Equal("Lyra", logic.ActiveCharacterKey);
    }

    [Fact]
    public void RemoveSession_SwitchesToRemainingCharacterOrNextRealm()
    {
        var logic = new RealmCharacterTabBarLogic();
        logic.UpsertSession(new CharacterTabSession { CharacterKey = "Kael", Name = "Kael", RealmName = "Valoria" });
        logic.UpsertSession(new CharacterTabSession { CharacterKey = "Mira", Name = "Mira", RealmName = "Valoria" });
        logic.UpsertSession(new CharacterTabSession { CharacterKey = "Lyra", Name = "Lyra", RealmName = "Eldergrove" });

        // Remove active Lyra (sole character in Eldergrove) -> Eldergrove group removed, restores Valoria's last active tab (Mira)
        var next = logic.RemoveSession("Lyra");
        Assert.NotNull(next);
        Assert.Equal("Mira", next!.CharacterKey);
        Assert.Single(logic.GetRealmGroups());

        // Remove Mira -> switches to remaining Kael in Valoria
        var afterMira = logic.RemoveSession("Mira");
        Assert.NotNull(afterMira);
        Assert.Equal("Kael", afterMira!.CharacterKey);

        // Remove Kael -> no sessions left
        var afterKael = logic.RemoveSession("Kael");
        Assert.Null(afterKael);
        Assert.Empty(logic.GetRealmGroups());
    }

    [Fact]
    public void UpdateVitals_ClampsAndUpdatesLiveValues()
    {
        var logic = new RealmCharacterTabBarLogic();
        logic.UpsertSession(new CharacterTabSession
        {
            CharacterKey = "Kael",
            Name = "Kael",
            RealmName = "Valoria",
            Level = 10,
            CurrentHp = 100,
            MaxHp = 100,
        });

        bool updated = logic.UpdateVitals("Kael", currentHp: 85, maxHp: 120, currentMp: 40, maxMp: 50, level: 11, className: "Warrior");
        Assert.True(updated);

        var session = logic.FindSession("Kael")!;
        Assert.Equal(85, session.CurrentHp);
        Assert.Equal(120, session.MaxHp);
        Assert.Equal(40, session.CurrentMp);
        Assert.Equal(50, session.MaxMp);
        Assert.Equal(11, session.Level);
        Assert.Equal("Warrior", session.ClassName);
    }

    [Fact]
    public void FormatIdentityLabel_RespectsGranularTogglesAndCondensedPreset()
    {
        var session = new CharacterTabSession
        {
            CharacterKey = "Kael",
            Name = "Kael",
            Level = 14,
            ClassName = "Warrior",
        };

        var expanded = CharacterTabDisplayOptions.CreateExpanded();
        Assert.True(expanded.ShowHpMpBars);
        Assert.Equal("Kael · Lv 14", RealmCharacterTabBarLogic.FormatIdentityLabel(session, expanded));

        expanded.ShowClass = true;
        Assert.Equal("Kael · Lv 14 · Warrior", RealmCharacterTabBarLogic.FormatIdentityLabel(session, expanded));

        var condensed = CharacterTabDisplayOptions.CreateCondensed();
        Assert.False(condensed.ShowHpMpBars);
        Assert.False(condensed.ShowHpMpNumbers);
        Assert.Equal("Kael", RealmCharacterTabBarLogic.FormatIdentityLabel(session, condensed));

        // All identity toggles off still falls back to character name
        var allOff = new CharacterTabDisplayOptions
        {
            ShowName = false,
            ShowLevel = false,
            ShowClass = false,
        };
        Assert.Equal("Kael", RealmCharacterTabBarLogic.FormatIdentityLabel(session, allOff));
    }

    [Fact]
    public void UiPreferencesStore_PersistsGlobalCharacterTabOptionsAlongsideCharacters()
    {
        string tempFile = Path.Combine(Path.GetTempPath(), $"mud_prefs_{Guid.NewGuid():N}.json");
        try
        {
            UiPreferencesStore.SaveForCharacter("Kael", new UiPreferencesData { Theme = "ObsidianGlass", LayoutLocked = true }, tempFile);

            var global = new GlobalUiPreferencesData
            {
                CharacterTabs = new CharacterTabDisplayOptions
                {
                    ExpandedMode = false,
                    ShowName = true,
                    ShowLevel = true,
                    ShowClass = true,
                    ShowHpMpBars = false,
                    ShowHpMpNumbers = true,
                },
            };
            UiPreferencesStore.SaveGlobal(global, tempFile);

            var loadedGlobal = UiPreferencesStore.LoadGlobal(tempFile);
            Assert.False(loadedGlobal.CharacterTabs.ExpandedMode);
            Assert.False(loadedGlobal.CharacterTabs.ShowHpMpBars);
            Assert.True(loadedGlobal.CharacterTabs.ShowHpMpNumbers);
            Assert.True(loadedGlobal.CharacterTabs.ShowLevel);
            Assert.True(loadedGlobal.CharacterTabs.ShowClass);

            var loadedKael = UiPreferencesStore.LoadForCharacter("Kael", tempFile);
            Assert.True(loadedKael.LayoutLocked);
        }
        finally
        {
            if (File.Exists(tempFile)) File.Delete(tempFile);
        }
    }

    [Fact]
    public void SelectRealm_RemembersLastActiveCharacterTabInEachRealm()
    {
        var logic = new RealmCharacterTabBarLogic();
        logic.UpsertSession(new CharacterTabSession { CharacterKey = "Kael", Name = "Kael", RealmName = "Valoria" });
        logic.UpsertSession(new CharacterTabSession { CharacterKey = "Mira", Name = "Mira", RealmName = "Valoria" });
        logic.UpsertSession(new CharacterTabSession { CharacterKey = "Bram", Name = "Bram", RealmName = "Valoria" });
        logic.UpsertSession(new CharacterTabSession { CharacterKey = "Lyra", Name = "Lyra", RealmName = "Eldergrove" });
        logic.UpsertSession(new CharacterTabSession { CharacterKey = "Thane", Name = "Thane", RealmName = "Eldergrove" });

        // Select Mira in Valoria, then switch to Eldergrove (Thane was last active there)
        logic.SelectCharacter("Mira");
        Assert.Equal("Mira", logic.ActiveCharacterKey);

        var elder = logic.SelectRealm("Eldergrove");
        Assert.Equal("Thane", elder?.CharacterKey);

        // Switch to Lyra in Eldergrove, then switch back to Valoria -> should restore Mira (not Kael)
        logic.SelectCharacter("Lyra");
        var valoria = logic.SelectRealm("Valoria");
        Assert.Equal("Mira", valoria?.CharacterKey);
        Assert.Equal("Mira", logic.ActiveCharacterKey);

        // Switch back to Eldergrove -> should restore Lyra (not Thane)
        var elderAgain = logic.SelectRealm("Eldergrove");
        Assert.Equal("Lyra", elderAgain?.CharacterKey);
        Assert.Equal("Lyra", logic.ActiveCharacterKey);
    }
}
