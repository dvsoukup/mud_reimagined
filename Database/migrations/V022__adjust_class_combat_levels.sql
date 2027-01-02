-- Adjust all class combat levels down by 2 to match canonical MajorMUD progression
-- (e.g., Priest 3 -> 1, Mage 3 -> 1, Warrior 6 -> 4, Paladin 6 -> 4, Witchunter 7 -> 5).
UPDATE content.character_classes
SET combat = GREATEST(0, combat - 2);
