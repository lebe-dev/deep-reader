-- +goose Up
ALTER TABLE progress ADD COLUMN read_boundary INTEGER
    CHECK (read_boundary BETWEEN -1 AND 2147483647);

-- +goose Down
ALTER TABLE progress DROP COLUMN read_boundary;
