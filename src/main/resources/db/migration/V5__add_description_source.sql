ALTER TABLE jobs
    ADD COLUMN description_source TEXT
        CHECK (description_source IN ('greenhouse', 'labeled', 'page_text', 'browser', 'none'));
