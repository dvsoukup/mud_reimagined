param(
    [string]$MdbPath = (Join-Path $PSScriptRoot "..\content\Paramud Data 1.6 Final 2-2-24.mdb"),
    [string]$OutPath = (Join-Path $PSScriptRoot "..\Server\src\main\resources\world\world_rooms.tsv")
)

$ErrorActionPreference = "Stop"

if ([IntPtr]::Size -ne 4) {
    $ps32 = "C:\Windows\SysWOW64\WindowsPowerShell\v1.0\powershell.exe"
    & $ps32 -NoProfile -ExecutionPolicy Bypass -File $PSCommandPath -MdbPath $MdbPath -OutPath $OutPath
    exit $LASTEXITCODE
}

$resolvedMdb = (Resolve-Path $MdbPath).Path
$outDir = Split-Path -Parent $OutPath
if (-not (Test-Path $outDir)) {
    New-Item -ItemType Directory -Path $outDir -Force | Out-Null
}

Write-Host "Opening MDB: $resolvedMdb"
$conn = New-Object System.Data.OleDb.OleDbConnection("Provider=Microsoft.Jet.OLEDB.4.0;Data Source=$resolvedMdb;")
$conn.Open()

# 1. Load Monsters lookup (Number -> Name, Hostile)
$monsters = @{}
$cmd = $conn.CreateCommand()
$cmd.CommandText = "SELECT [Number], [Name], [Align] FROM Monsters"
$reader = $cmd.ExecuteReader()
while ($reader.Read()) {
    $id = [int]$reader["Number"]
    $name = if ($reader["Name"] -is [DBNull]) { "" } else { ([string]$reader["Name"]).Trim() -replace "[\t\r\n|;:]", " " }
    $align = if ($reader["Align"] -is [DBNull]) { 0 } else { [int]$reader["Align"] }
    # In MajorMUD/Paramud, Align <= 2 (Evil/Chaotic/Neutral-hostile) or negative is generally hostile; friendly town NPCs have high positive align or specific roles
    $hostile = if ($align -ge 3) { 0 } else { 1 }
    $monsters[$id] = @{ Name = $name; Hostile = $hostile }
}
$reader.Close()
Write-Host ("Loaded {0} monsters/NPCs" -f $monsters.Count)

function Classify-Biome {
    param([int]$MapNum, [string]$Name, [int]$Light)
    $n = $Name.ToLowerInvariant()

    if ($n -match "blue tower") { return "blue_tower" }
    if ($n -match "silvermere" -or $n -match "estwall|westwall|river st|bridge st|brass st|guild st|crown st|mystic alley|town gates|lucky strike|warehouse district|bank of albion|albion") {
        if ($MapNum -eq 5 -or $n -match "shadowmere") { return "shadowmere" }
        return "silvermere"
    }
    if ($n -match "shadowmere") { return "shadowmere" }
    if ($n -match "newhaven") { return "newhaven" }
    if ($n -match "tasloi village|dusty village|village|town|street|alley|square|market|tavern|inn|bank|shop|store|guild|armoury|armory|weapon|blacksmith|courtyard|bailey|plaza|harbor|wharf|dock") {
        if ($n -match "dock|wharf|harbor") { return "river" }
        if ($n -match "dusty village") { return "desert" }
        if ($n -match "tasloi") { return "jungle" }
        return "town"
    }
    if ($n -match "sewer|drain|cesspool|sludge") { return "sewer" }
    if ($n -match "graveyard|cemetary|cemetery|crypt|tomb|mausoleum|barrow|catacomb") { return "graveyard" }
    if ($n -match "ocean|sea |lagoon|reef|deep water|shallows|underwater") { return "ocean" }
    if ($n -match "beach|shoreline|coast|sandbar") { return "beach" }
    if ($n -match "river|lake|stream|waterfall|pond|bridge|brook|ford|canal") { return "river" }
    if ($n -match "desert|dune|pyramid|oasis|sand|arid|scorching|wastes") { return "desert" }
    if ($n -match "frozen|tundra|glacier|ice|icy|snow|frost|blizzard|arctic") { return "tundra" }
    if ($n -match "crater|volcan|lava|magma|ash|obsidian|inferno|brimstone|fiery|smoking") { return "volcanic" }
    if ($n -match "swamp|marsh|bog|mire|fen|bayou|murky") { return "swamp" }
    if ($n -match "jungle|rainforest|vine|canopy") { return "jungle" }
    if ($n -match "darkwood|blackwood|forest|woods|grove|glade|thicket|orchard|clearing|fungus") { return "darkwood" }
    if ($n -match "mountain|cliff|peak|ridge|plateau|foothill|hill|pass|crag|canyon|gorge|mesa|valley|highland|stair") { return "mountain" }
    if ($n -match "temple|shrine|sanctuary|cathedral|chapel|altar|monastery|abbey|palace|throne|hallway|library|chamber|castle|fortress|keep|citadel|tower|barracks|armory|prison|cell") {
        if ($n -match "crimson|planar|plane|void|astral|ethereal|negative power") { return "planar" }
        return "temple"
    }
    if ($n -match "plane|planar|void|astral|ethereal|crimson|portal|nexus|rift") { return "planar" }
    if ($n -match "road|trail|path|highway|lane|way|crossroad|fork|meadow|field|plain|grassland|pasture|farm") { return "road" }
    if ($n -match "cave|cavern|mine|tunnel|grotto|chasm|pit|underdark|undermountain|hollow|lair|den|burrow") { return "cave" }
    if ($n -match "dungeon|passage|corridor|vault|cellar|basement|ruin|labyrinth|maze|stone") { return "dungeon" }

    if ($Light -lt -50) { return "cave" }
    switch ($MapNum) {
        1 { return "road" }
        2 { return "mountain" }
        3 { return "cave" }
        5 { return "shadowmere" }
        6 { return "volcanic" }
        7 { return "dungeon" }
        8 { return "cave" }
        9 { return "sewer" }
        12 { return "desert" }
        13 { return "temple" }
        16 { return "jungle" }
        default { return "dungeon" }
    }
}

$dirCols = @("N", "NE", "E", "SE", "S", "SW", "W", "NW", "U", "D")
$exitRegex = [regex]'^(\d+)/(\d+)'
$lairRegex = [regex]'\(Max\s+(\d+)\):\s*(.*)$'

# 2. Stream all Rooms to UTF-8 TSV
$cmd.CommandText = "SELECT [Map Number], [Room Number], [Name], [Light], [Shop], [NPC], [Lair], [N], [NE], [E], [SE], [S], [SW], [W], [NW], [U], [D] FROM Rooms ORDER BY [Map Number], [Room Number]"
$reader = $cmd.ExecuteReader()

$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
$writer = New-Object System.IO.StreamWriter($OutPath, $false, $utf8NoBom)

$count = 0
$biomeCounts = @{}

while ($reader.Read()) {
    $mapNum = [int]$reader["Map Number"]
    $roomNum = [int]$reader["Room Number"]
    $id = "$mapNum/$roomNum"
    $rawName = if ($reader["Name"] -is [DBNull]) { "Unnamed Room" } else { ([string]$reader["Name"]).Trim() }
    $name = $rawName -replace "[\t\r\n]", " "
    if ([string]::IsNullOrWhiteSpace($name)) { $name = "Unnamed Room" }

    $light = if ($reader["Light"] -is [DBNull]) { 0 } else { [int]$reader["Light"] }
    $shop = if ($reader["Shop"] -is [DBNull]) { 0 } else { [int]$reader["Shop"] }
    $npcId = if ($reader["NPC"] -is [DBNull]) { 0 } else { [int]$reader["NPC"] }
    $lairRaw = if ($reader["Lair"] -is [DBNull]) { "" } else { ([string]$reader["Lair"]).Trim() }

    $biome = Classify-Biome -MapNum $mapNum -Name $name -Light $light
    if (-not $biomeCounts.ContainsKey($biome)) { $biomeCounts[$biome] = 0 }
    $biomeCounts[$biome]++

    # Build compact entity list: id:name:hostile separated by |
    # Up to 3 representative entities per room (NPC first, then Lair monsters up to Max)
    $entities = New-Object System.Collections.Generic.List[string]
    if ($npcId -gt 0 -and $monsters.ContainsKey($npcId)) {
        $m = $monsters[$npcId]
        $entities.Add("$npcId`:$($m.Name)`:0")
    }
    if (-not [string]::IsNullOrWhiteSpace($lairRaw)) {
        $lm = $lairRegex.Match($lairRaw)
        if ($lm.Success) {
            $maxSpawns = [Math]::Min(3, [Math]::Max(1, [int]$lm.Groups[1].Value))
            $idParts = $lm.Groups[2].Value.Split(',') | Where-Object { $_ -match '^\s*\d+\s*$' }
            $added = 0
            foreach ($p in $idParts) {
                if ($added -ge $maxSpawns) { break }
                $mid = [int]$p.Trim()
                if ($monsters.ContainsKey($mid)) {
                    $m = $monsters[$mid]
                    $entities.Add("$mid`:$($m.Name)`:$($m.Hostile)")
                    $added++
                }
            }
        }
    }
    $entityStr = [string]::Join("|", $entities)

    # Parse exits: DIR=targetId:targetMap:isDoor
    $exits = New-Object System.Collections.Generic.List[string]
    foreach ($d in $dirCols) {
        $val = if ($reader[$d] -is [DBNull]) { "" } else { ([string]$reader[$d]).Trim() }
        if ([string]::IsNullOrWhiteSpace($val) -or $val -eq "0") { continue }
        $em = $exitRegex.Match($val)
        if (-not $em.Success) { continue }
        $tMap = [int]$em.Groups[1].Value
        $tRoom = [int]$em.Groups[2].Value
        if ($tMap -le 0 -or $tRoom -le 0) { continue }
        $isDoor = if ($val -match "\(Door") { 1 } else { 0 }
        $exits.Add("$d=$tMap/$tRoom`:$tMap`:$isDoor")
    }
    $exitsStr = [string]::Join(";", $exits)

    # TSV columns: id, map, room, name, biome, light, shopId, npcId, entities, exits
    $writer.WriteLine("$id`t$mapNum`t$roomNum`t$name`t$biome`t$light`t$shop`t$npcId`t$entityStr`t$exitsStr")
    $count++
}

$reader.Close()
$writer.Close()
$conn.Close()

Write-Host "Exported $count rooms to $OutPath"
Write-Host "=== BIOME DISTRIBUTION ==="
$biomeCounts.GetEnumerator() | Sort-Object Value -Descending | ForEach-Object {
    Write-Host ("  {0,-14} : {1,6}" -f $_.Key, $_.Value)
}
