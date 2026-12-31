namespace MudReimagined.Features.UI;

/// <summary>
/// Live session metadata for a character tab grouped under a realm.
/// </summary>
public sealed class CharacterTabSession
{
    public required string CharacterKey { get; init; }
    public string Name { get; set; } = "";
    public int RealmId { get; set; }
    public string RealmName { get; set; } = "Silvermere";
    public string ClassName { get; set; } = "";
    public int Level { get; set; } = 1;
    public int CurrentHp { get; set; } = 100;
    public int MaxHp { get; set; } = 100;
    public int CurrentMp { get; set; } = 0;
    public int MaxMp { get; set; } = 0;
    public string RoomId { get; set; } = "";
    public string CharacterId { get; set; } = "";
}

/// <summary>
/// Read-only view of a realm group and its logged-in characters.
/// </summary>
public sealed record RealmTabGroup(
    string RealmName,
    int RealmId,
    IReadOnlyList<CharacterTabSession> Characters);

/// <summary>
/// Pure, testable state and grouping model for the Realm &amp; Character Tab Bar.
/// Characters in the same realm group together under one realm tab; characters in
/// different realms drop into separate realm groups.
/// </summary>
public sealed class RealmCharacterTabBarLogic
{
    private readonly List<string> _realmOrder = new();
    private readonly Dictionary<string, List<CharacterTabSession>> _sessionsByRealm = new(StringComparer.OrdinalIgnoreCase);
    private readonly Dictionary<string, string> _lastActiveCharacterByRealm = new(StringComparer.OrdinalIgnoreCase);

    public string? ActiveRealmName { get; private set; }
    public string? ActiveCharacterKey { get; private set; }

    public int TotalCharacterCount => _sessionsByRealm.Values.Sum(list => list.Count);

    public CharacterTabSession? ActiveSession =>
        string.IsNullOrEmpty(ActiveCharacterKey) ? null : FindSession(ActiveCharacterKey);

    public IReadOnlyList<RealmTabGroup> GetRealmGroups()
    {
        var result = new List<RealmTabGroup>(_realmOrder.Count);
        foreach (string realm in _realmOrder)
        {
            if (_sessionsByRealm.TryGetValue(realm, out var chars) && chars.Count > 0)
            {
                result.Add(new RealmTabGroup(realm, chars[0].RealmId, chars.AsReadOnly()));
            }
        }
        return result;
    }

    public IReadOnlyList<CharacterTabSession> GetActiveRealmCharacters()
    {
        if (string.IsNullOrEmpty(ActiveRealmName))
        {
            return Array.Empty<CharacterTabSession>();
        }

        return _sessionsByRealm.TryGetValue(ActiveRealmName, out var list)
            ? list.AsReadOnly()
            : Array.Empty<CharacterTabSession>();
    }

    /// <summary>
    /// Adds or updates a logged-in character session under its realm group.
    /// If the realm already exists, the character is grouped under it; otherwise a new realm group is created.
    /// </summary>
    public CharacterTabSession UpsertSession(CharacterTabSession session, bool activate = true)
    {
        ArgumentNullException.ThrowIfNull(session);
        string normalizedRealm = NormalizeRealmName(session.RealmName);
        session.RealmName = normalizedRealm;

        var existing = FindSession(session.CharacterKey);
        if (existing is not null)
        {
            existing.Name = string.IsNullOrWhiteSpace(session.Name) ? existing.Name : session.Name;
            existing.ClassName = string.IsNullOrWhiteSpace(session.ClassName) ? existing.ClassName : session.ClassName;
            existing.Level = session.Level > 0 ? session.Level : existing.Level;
            existing.MaxHp = session.MaxHp > 0 ? session.MaxHp : existing.MaxHp;
            existing.CurrentHp = Math.Clamp(session.CurrentHp, 0, Math.Max(1, existing.MaxHp));
            existing.MaxMp = Math.Max(0, session.MaxMp);
            existing.CurrentMp = Math.Clamp(session.CurrentMp, 0, Math.Max(0, existing.MaxMp));
            if (!string.IsNullOrWhiteSpace(session.RoomId)) existing.RoomId = session.RoomId;
            if (!string.IsNullOrWhiteSpace(session.CharacterId)) existing.CharacterId = session.CharacterId;

            if (activate)
            {
                ActiveRealmName = existing.RealmName;
                ActiveCharacterKey = existing.CharacterKey;
                _lastActiveCharacterByRealm[existing.RealmName] = existing.CharacterKey;
            }
            return existing;
        }

        if (!_sessionsByRealm.TryGetValue(normalizedRealm, out var realmList))
        {
            realmList = new List<CharacterTabSession>();
            _sessionsByRealm[normalizedRealm] = realmList;
            _realmOrder.Add(normalizedRealm);
        }

        realmList.Add(session);
        if (activate || string.IsNullOrEmpty(ActiveCharacterKey))
        {
            ActiveRealmName = normalizedRealm;
            ActiveCharacterKey = session.CharacterKey;
            _lastActiveCharacterByRealm[normalizedRealm] = session.CharacterKey;
        }
        else if (!_lastActiveCharacterByRealm.ContainsKey(normalizedRealm))
        {
            _lastActiveCharacterByRealm[normalizedRealm] = session.CharacterKey;
        }

        return session;
    }

    /// <summary>
    /// Updates live vitals/level/class for an existing character session.
    /// </summary>
    public bool UpdateVitals(
        string characterKey,
        int currentHp,
        int maxHp,
        int currentMp,
        int maxMp,
        int level = 0,
        string? className = null)
    {
        var session = FindSession(characterKey);
        if (session is null) return false;

        session.MaxHp = Math.Max(1, maxHp);
        session.CurrentHp = Math.Clamp(currentHp, 0, session.MaxHp);
        session.MaxMp = Math.Max(0, maxMp);
        session.CurrentMp = Math.Clamp(currentMp, 0, session.MaxMp);
        if (level > 0) session.Level = level;
        if (!string.IsNullOrWhiteSpace(className)) session.ClassName = className;
        return true;
    }

    /// <summary>
    /// Selects a realm tab and restores whichever character tab was last active in that realm
    /// (falling back to the first character if none was recorded or that character logged out).
    /// </summary>
    public CharacterTabSession? SelectRealm(string realmName)
    {
        string normalized = NormalizeRealmName(realmName);
        if (!_sessionsByRealm.TryGetValue(normalized, out var chars) || chars.Count == 0)
        {
            return null;
        }

        ActiveRealmName = normalized;
        var current = chars.FirstOrDefault(c => string.Equals(c.CharacterKey, ActiveCharacterKey, StringComparison.OrdinalIgnoreCase));
        if (current is null && _lastActiveCharacterByRealm.TryGetValue(normalized, out var lastKey))
        {
            current = chars.FirstOrDefault(c => string.Equals(c.CharacterKey, lastKey, StringComparison.OrdinalIgnoreCase));
        }
        current ??= chars[0];
        ActiveCharacterKey = current.CharacterKey;
        _lastActiveCharacterByRealm[normalized] = current.CharacterKey;
        return current;
    }

    /// <summary>
    /// Selects an individual character tab by key and activates its parent realm.
    /// </summary>
    public CharacterTabSession? SelectCharacter(string characterKey)
    {
        var session = FindSession(characterKey);
        if (session is null) return null;

        ActiveRealmName = session.RealmName;
        ActiveCharacterKey = session.CharacterKey;
        _lastActiveCharacterByRealm[session.RealmName] = session.CharacterKey;
        return session;
    }

    /// <summary>
    /// Removes a logged-out character session. Removes the realm group if no characters remain in it,
    /// and selects the next available character session (if any).
    /// </summary>
    public CharacterTabSession? RemoveSession(string characterKey)
    {
        var session = FindSession(characterKey);
        if (session is null) return ActiveSession;

        if (_sessionsByRealm.TryGetValue(session.RealmName, out var list))
        {
            list.RemoveAll(c => string.Equals(c.CharacterKey, characterKey, StringComparison.OrdinalIgnoreCase));
            if (list.Count == 0)
            {
                _sessionsByRealm.Remove(session.RealmName);
                _realmOrder.RemoveAll(r => string.Equals(r, session.RealmName, StringComparison.OrdinalIgnoreCase));
                _lastActiveCharacterByRealm.Remove(session.RealmName);
            }
            else if (_lastActiveCharacterByRealm.TryGetValue(session.RealmName, out var lastInRealm) &&
                     string.Equals(lastInRealm, characterKey, StringComparison.OrdinalIgnoreCase))
            {
                _lastActiveCharacterByRealm[session.RealmName] = list[0].CharacterKey;
            }
        }

        if (string.Equals(ActiveCharacterKey, characterKey, StringComparison.OrdinalIgnoreCase))
        {
            if (ActiveRealmName is not null &&
                _sessionsByRealm.TryGetValue(ActiveRealmName, out var remainingInRealm) &&
                remainingInRealm.Count > 0)
            {
                ActiveCharacterKey = remainingInRealm[0].CharacterKey;
                _lastActiveCharacterByRealm[ActiveRealmName] = ActiveCharacterKey;
            }
            else if (_realmOrder.Count > 0 &&
                     _sessionsByRealm.TryGetValue(_realmOrder[0], out var nextRealmChars) &&
                     nextRealmChars.Count > 0)
            {
                ActiveRealmName = _realmOrder[0];
                var restored = _lastActiveCharacterByRealm.TryGetValue(ActiveRealmName, out var rememberedKey)
                    ? nextRealmChars.FirstOrDefault(c => string.Equals(c.CharacterKey, rememberedKey, StringComparison.OrdinalIgnoreCase))
                    : null;
                ActiveCharacterKey = (restored ?? nextRealmChars[0]).CharacterKey;
                _lastActiveCharacterByRealm[ActiveRealmName] = ActiveCharacterKey;
            }
            else
            {
                ActiveRealmName = null;
                ActiveCharacterKey = null;
            }
        }

        return ActiveSession;
    }

    public void Clear()
    {
        _realmOrder.Clear();
        _sessionsByRealm.Clear();
        _lastActiveCharacterByRealm.Clear();
        ActiveRealmName = null;
        ActiveCharacterKey = null;
    }

    public CharacterTabSession? FindSession(string characterKey)
    {
        if (string.IsNullOrWhiteSpace(characterKey)) return null;
        foreach (var list in _sessionsByRealm.Values)
        {
            var match = list.FirstOrDefault(c => string.Equals(c.CharacterKey, characterKey, StringComparison.OrdinalIgnoreCase));
            if (match is not null) return match;
        }
        return null;
    }

    /// <summary>
    /// Formats the identity portion of a character tab according to the user's <see cref="CharacterTabDisplayOptions"/>.
    /// Guarantees a non-empty fallback label even if all identity toggles are turned off.
    /// </summary>
    public static string FormatIdentityLabel(CharacterTabSession session, CharacterTabDisplayOptions options)
    {
        var parts = new List<string>(3);
        if (options.ShowName && !string.IsNullOrWhiteSpace(session.Name))
        {
            parts.Add(session.Name);
        }
        if (options.ShowLevel && session.Level > 0)
        {
            parts.Add($"Lv {session.Level}");
        }
        if (options.ShowClass && !string.IsNullOrWhiteSpace(session.ClassName))
        {
            parts.Add(session.ClassName);
        }

        if (parts.Count == 0)
        {
            return string.IsNullOrWhiteSpace(session.Name) ? "Hero" : session.Name;
        }

        return string.Join(" · ", parts);
    }

    public static string NormalizeRealmName(string? realmName) =>
        string.IsNullOrWhiteSpace(realmName) ? "Silvermere" : realmName.Trim();
}
