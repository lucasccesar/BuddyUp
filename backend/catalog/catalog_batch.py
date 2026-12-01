import json
from datetime import date, datetime
from decimal import Decimal
from uuid import UUID, uuid4

import psycopg
from psycopg.types.json import Jsonb

from catalog_format import CATALOG_TABLES


def catalog_json(value):
    def encode_scalar(item):
        if isinstance(item, (UUID, date, datetime, Decimal)):
            return str(item)
        raise TypeError(f"Unsupported catalog value: {type(item).__name__}")

    return json.dumps(value, ensure_ascii=False, default=encode_scalar)


def stage_batch(connection, snapshot, filename):
    errors = snapshot.report()["errors"]
    sources = sorted({
        row.fields["source_catalog"]
        for table in CATALOG_TABLES
        for row in snapshot.tables[table].values()
    })
    payload = None
    preview = []
    batch_id = uuid4()
    with connection.transaction():
        connection.execute("select pg_advisory_xact_lock_shared(hashtext('buddyup:initial-catalog')::bigint)")
        revision, initial_snapshot = connection.execute("""
            select revision, (select sha256 from buddyup.catalog_initial_snapshot)
            from buddyup.catalog_change_revision where singleton
        """).fetchone()
        if not errors:
            data = {table: [row.fields for row in snapshot.tables[table].values()] for table in CATALOG_TABLES}
            payload = Jsonb(data, dumps=catalog_json)
            try:
                with connection.transaction():
                    preview = connection.execute("select buddyup.catalog_process_batch(%s, false)", (payload,)).fetchone()[0]
            except (psycopg.IntegrityError, psycopg.DataError) as failure:
                constraint = failure.diag.constraint_name or failure.sqlstate
                errors.append({"sheet": "catalog", "row": None, "column": None,
                               "reason": f"registro incompatível com a estrutura do catálogo ({constraint})"})
                payload = None
        status = "INVALID" if errors else "READY"
        connection.execute("""
            insert into buddyup.catalog_import_batch
                (id, filename, sha256, status, sources, preview, errors, payload, base_revision, base_snapshot_sha)
            values (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s)
        """, (batch_id, filename, snapshot.sha256, status, Jsonb(sources), Jsonb(preview), Jsonb(errors),
              payload, revision, initial_snapshot))
    return {"batchId": str(batch_id), "status": status, "sources": sources, "preview": preview, "errors": errors}
