-- V021: Normalize class/killer statue item names in content.items
-- e.g. "a statue of bard" -> "statue of a bard", "a statue of a killer" -> "statue of a killer"

UPDATE content.items SET name = 'statue of a killer'      WHERE id = 977  AND LOWER(TRIM(name)) = 'a statue of a killer';
UPDATE content.items SET name = 'statue of a warrior'     WHERE id = 1373 AND LOWER(TRIM(name)) = 'a statue of warrior';
UPDATE content.items SET name = 'statue of a witchhunter' WHERE id = 1401 AND LOWER(TRIM(name)) = 'a statue of witchhunter';
UPDATE content.items SET name = 'statue of a paladin'     WHERE id = 1402 AND LOWER(TRIM(name)) = 'a statue of paladin';
UPDATE content.items SET name = 'statue of a cleric'      WHERE id = 1403 AND LOWER(TRIM(name)) = 'a statue of cleric';
UPDATE content.items SET name = 'statue of a priest'      WHERE id = 1404 AND LOWER(TRIM(name)) = 'a statue of priest';
UPDATE content.items SET name = 'statue of a missionary'  WHERE id = 1405 AND LOWER(TRIM(name)) = 'a statue of missionary';
UPDATE content.items SET name = 'statue of a ninja'       WHERE id = 1406 AND LOWER(TRIM(name)) = 'a statue of ninja';
UPDATE content.items SET name = 'statue of a thief'       WHERE id = 1407 AND LOWER(TRIM(name)) = 'a statue of thief';
UPDATE content.items SET name = 'statue of a bard'        WHERE id = 1408 AND LOWER(TRIM(name)) = 'a statue of bard';
UPDATE content.items SET name = 'statue of a gypsy'       WHERE id = 1409 AND LOWER(TRIM(name)) = 'a statue of gypsy';
UPDATE content.items SET name = 'statue of a warlock'     WHERE id = 1410 AND LOWER(TRIM(name)) = 'a statue of warlock';
UPDATE content.items SET name = 'statue of a mage'        WHERE id = 1411 AND LOWER(TRIM(name)) = 'a statue of mage';
UPDATE content.items SET name = 'statue of a druid'       WHERE id = 1412 AND LOWER(TRIM(name)) = 'a statue of druid';
UPDATE content.items SET name = 'statue of a ranger'      WHERE id = 1413 AND LOWER(TRIM(name)) = 'a statue of ranger';
UPDATE content.items SET name = 'statue of a mystic'      WHERE id = 1414 AND LOWER(TRIM(name)) = 'a statue of mystic';
