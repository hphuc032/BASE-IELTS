-- Test-only allowance for the V21 private Passage writer helper.
GRANT SELECT (passage_version_id, paragraph_id) ON content_reading.evidence TO content_reading_writer_owner;
