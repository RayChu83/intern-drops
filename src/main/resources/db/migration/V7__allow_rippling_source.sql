ALTER TABLE jobs
    DROP CONSTRAINT jobs_description_source_check,
    ADD CONSTRAINT jobs_description_source_check
        CHECK (description_source IN ('greenhouse', 'rippling', 'labeled', 'page_text', 'browser', 'none'));
