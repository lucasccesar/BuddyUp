CREATE TABLE buddyup.catalog_change_revision (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    revision bigint NOT NULL CHECK (revision >= 0)
);

INSERT INTO buddyup.catalog_change_revision (revision) VALUES (0);

CREATE TABLE buddyup.catalog_import_batch (
    id uuid PRIMARY KEY,
    filename text NOT NULL,
    sha256 text NOT NULL CHECK (sha256 ~ '^[a-f0-9]{64}$'),
    status text NOT NULL CHECK (status IN ('READY', 'INVALID', 'APPLIED')),
    sources jsonb NOT NULL CHECK (jsonb_typeof(sources) = 'array'),
    preview jsonb NOT NULL CHECK (jsonb_typeof(preview) = 'array'),
    errors jsonb NOT NULL CHECK (jsonb_typeof(errors) = 'array'),
    payload jsonb CHECK (jsonb_typeof(payload) = 'object'),
    base_revision bigint NOT NULL,
    base_snapshot_sha text,
    created_at timestamptz NOT NULL DEFAULT now(),
    applied_at timestamptz,
    applied_by uuid REFERENCES buddyup.account (id),
    reason text,
    CONSTRAINT ck_catalog_batch_payload CHECK ((status = 'READY') = (payload IS NOT NULL)),
    CONSTRAINT ck_catalog_batch_application CHECK (
        (status = 'APPLIED') = (applied_at IS NOT NULL AND applied_by IS NOT NULL AND reason IS NOT NULL))
);

CREATE INDEX ix_catalog_import_batch_recent ON buddyup.catalog_import_batch (created_at DESC, id DESC);
CREATE INDEX ix_spot_publication_active_mode
    ON buddyup.spot_publication (source_catalog, game_id, mode_id, id) WHERE status IN ('OPEN', 'FULL');
CREATE INDEX ix_recruitment_publication_active_mode
    ON buddyup.recruitment_publication (source_catalog, game_id, mode_id, id) WHERE status IN ('OPEN', 'FULL');

CREATE TABLE buddyup.catalog_mode_audit (
    id uuid PRIMARY KEY,
    actor_id uuid NOT NULL REFERENCES buddyup.account (id),
    source_catalog text NOT NULL,
    mode_id uuid NOT NULL,
    occurred_at timestamptz NOT NULL,
    reason text NOT NULL
);

CREATE FUNCTION buddyup.catalog_process_batch(payload jsonb, apply_changes boolean)
RETURNS jsonb LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp AS $$
DECLARE
    sheet text;
    target regclass;
    keys text;
    key_names text[];
    key_match text;
    assignments text;
    sheet_preview jsonb;
    preview jsonb := '[]'::jsonb;
BEGIN
    FOREACH sheet IN ARRAY ARRAY[
        'games', 'platforms', 'game_platforms', 'rank_sets', 'ranks', 'game_modes', 'mode_party_sizes',
        'game_roles', 'mode_roles', 'game_servers', 'mode_servers', 'mode_crossplay', 'mode_platforms',
        'mode_team_sides', 'mode_eligibility_rules', 'game_maps', 'mode_maps'
    ] LOOP
        target := format('buddyup.%I', 'catalog_' || sheet)::regclass;
        SELECT string_agg(format('%I', attribute.attname), ', ' ORDER BY part.ordinality),
               array_agg(attribute.attname::text ORDER BY part.ordinality),
               string_agg(format('current.%1$I = incoming.%1$I', attribute.attname), ' AND ' ORDER BY part.ordinality)
        INTO keys, key_names, key_match
        FROM pg_index index_definition
        CROSS JOIN LATERAL unnest(index_definition.indkey) WITH ORDINALITY AS part(number, ordinality)
        JOIN pg_attribute attribute ON attribute.attrelid = index_definition.indrelid AND attribute.attnum = part.number
        WHERE index_definition.indrelid = target AND index_definition.indisprimary;

        IF apply_changes THEN
            SELECT string_agg(format('%1$I = excluded.%1$I', attname), ', ' ORDER BY attnum) INTO assignments
            FROM pg_attribute
            WHERE attrelid = target AND attnum > 0 AND NOT attisdropped AND NOT (attname::text = ANY(key_names));
            EXECUTE format(
                'INSERT INTO %1$s AS current SELECT * FROM jsonb_populate_recordset(NULL::%1$s, $1) '
                'ON CONFLICT (%2$s) DO UPDATE SET %3$s WHERE current IS DISTINCT FROM excluded',
                target, keys, assignments
            ) USING payload -> sheet;
        ELSE
            EXECUTE format('CREATE TEMPORARY TABLE catalog_preview_rows (LIKE %s INCLUDING CONSTRAINTS) ON COMMIT DROP', target);
            EXECUTE format('INSERT INTO pg_temp.catalog_preview_rows SELECT * FROM jsonb_populate_recordset(NULL::%s, $1)', target)
                USING payload -> sheet;
            EXECUTE format($preview$
                WITH differences AS (
                    SELECT CASE WHEN current.source_catalog IS NULL THEN 'ADDED'
                                WHEN to_jsonb(current) IS DISTINCT FROM to_jsonb(incoming) THEN 'UPDATED'
                                ELSE 'UNCHANGED' END AS action,
                           to_jsonb(current) AS old_data,
                           to_jsonb(incoming) AS row_data
                    FROM pg_temp.catalog_preview_rows incoming LEFT JOIN %1$s current ON %2$s
                ), sample AS (
                    SELECT action, old_data, row_data, (
                        SELECT jsonb_object_agg(key, row_data -> key) FROM unnest($2) AS key
                    ) AS row_key
                    FROM differences WHERE action <> 'UNCHANGED'
                    ORDER BY row_data LIMIT 10
                )
                SELECT jsonb_build_object(
                    'table', $1, 'added', count(*) FILTER (WHERE action = 'ADDED'),
                    'updated', count(*) FILTER (WHERE action = 'UPDATED'),
                    'unchanged', count(*) FILTER (WHERE action = 'UNCHANGED'),
                    'sample', coalesce(
                        (SELECT jsonb_agg(jsonb_build_object('action', action, 'key', row_key,
                                                            'before', old_data, 'after', row_data)
                                          ORDER BY row_key) FROM sample),
                        '[]'::jsonb)
                ) FROM differences
                $preview$, target, key_match
            ) INTO sheet_preview USING sheet, key_names;
            DROP TABLE pg_temp.catalog_preview_rows;
            preview := preview || sheet_preview;
        END IF;
    END LOOP;
    RETURN preview;
END;
$$;
