UPDATE task
SET row_id = first_lane.id, version = task.version + 1
FROM (SELECT DISTINCT ON (board_id) board_id, id FROM rows ORDER BY board_id, position, id) first_lane
WHERE task.board_id = first_lane.board_id AND task.row_id IS NULL;
