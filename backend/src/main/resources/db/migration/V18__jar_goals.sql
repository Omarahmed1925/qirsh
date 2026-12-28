-- What the owner wants to save in a jar, in piasters. It moves no money.
ALTER TABLE jars ADD COLUMN goal BIGINT CONSTRAINT jars_goal_range CHECK (goal BETWEEN 1 AND 100000000);
