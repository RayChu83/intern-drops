CREATE TABLE seen_links (
    apply_url TEXT PRIMARY KEY
);

INSERT INTO seen_links (apply_url) SELECT apply_url FROM jobs;
