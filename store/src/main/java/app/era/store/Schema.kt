package app.era.store

/**
 * The full v1 schema from SYSTEM-DESIGN.md §3.1. Every table is created up front (tables are cheap),
 * so later milestones add code, not migrations. Change the schema only through a new [VERSION] and a
 * migration in [EraDb].
 */
object Schema {
    const val VERSION = 6

    /** Changes per version, applied in order by [EraDb.onUpgrade]; a fresh install runs [v1] then all of these. */
    val migrations: Map<Int, List<String>> = mapOf(
        // v2 (11 Dec 2026, PLAN.md R7.3): backups. Each vault value is also sealed to the backup key (SYSTEM-DESIGN.md §4.4.1)
        2 to listOf(
            "ALTER TABLE vault_cards ADD COLUMN number_backup BLOB",
            "ALTER TABLE vault_values ADD COLUMN value_backup BLOB",
            """CREATE TABLE backup_key (id INTEGER PRIMARY KEY CHECK (id = 1), key_id TEXT, public_key BLOB,
                private_wrapped BLOB, kdf TEXT, created INTEGER)""",
            "CREATE TABLE backup_log (id INTEGER PRIMARY KEY, ts INTEGER, action TEXT, file_name TEXT, bytes INTEGER, result TEXT)",
        ),
        // v3 (14 Dec 2026, PLAN.md R8, SYSTEM-DESIGN.md §3.6): automations and agents. Collections hold saves a job files away.
        3 to listOf(
            """CREATE TABLE automations (id TEXT PRIMARY KEY, request TEXT, name TEXT, trigger_json TEXT, action_json TEXT,
                flags TEXT, created INTEGER, signature BLOB, enabled INTEGER DEFAULT 1, next_at INTEGER, last_result TEXT)""",
            "CREATE TABLE automation_fires (job_id TEXT, fire_key TEXT, ts INTEGER, outcome TEXT, PRIMARY KEY(job_id, fire_key))",
            """CREATE TABLE notify_queue (id INTEGER PRIMARY KEY, kind TEXT, template TEXT, fields_json TEXT, created INTEGER,
                delivered INTEGER)""",
            """CREATE TABLE agent_cards (key TEXT PRIMARY KEY, agent TEXT, title TEXT, body_json TEXT, priority INTEGER,
                created INTEGER, expires INTEGER)""",
            "CREATE TABLE collections (name TEXT, save_id INTEGER, added INTEGER, PRIMARY KEY(name, save_id))",
            "CREATE TABLE file_index (folder TEXT, file_key TEXT, name TEXT, size INTEGER, seen INTEGER, PRIMARY KEY(folder, file_key))",
        ),
        // v4 (14 Dec 2026, PLAN.md R9, SYSTEM-DESIGN.md §3.7): routines, suggestions and trust
        4 to listOf(
            """CREATE TABLE routine_candidates (key TEXT PRIMARY KEY, pattern TEXT, trigger_json TEXT, action_json TEXT, evidence_json TEXT,
                strength REAL, state TEXT, declines INTEGER DEFAULT 0, muted_until INTEGER, job_id TEXT, first_seen INTEGER, updated INTEGER)""",
            """CREATE TABLE suggestions (id INTEGER PRIMARY KEY, kind TEXT, key TEXT UNIQUE, payload_json TEXT, score REAL,
                state TEXT, created INTEGER, shown INTEGER, expires INTEGER)""",
            "CREATE TABLE suggestion_stats (kind TEXT PRIMARY KEY, shown INTEGER, accepted INTEGER, declined INTEGER, streak INTEGER, quiet_until INTEGER)",
            "ALTER TABLE automations ADD COLUMN trust INTEGER DEFAULT 1",
            "ALTER TABLE automations ADD COLUMN trust_json TEXT",
            "CREATE TABLE named_places (label TEXT PRIMARY KEY, kind TEXT, key_hash BLOB)",
            "CREATE TABLE sms_seen (hash BLOB PRIMARY KEY, ts INTEGER)",
        ),
        // v5 (14 Dec 2026, PLAN.md R10, SYSTEM-DESIGN.md §3.8): files and photos on the phone, stored meaning vectors
        5 to listOf(
            """CREATE TABLE phone_files (uri TEXT PRIMARY KEY, kind TEXT, folder TEXT, name TEXT, mime TEXT, size INTEGER,
                modified INTEGER, item_id INTEGER, state TEXT, tries INTEGER DEFAULT 0, indexed INTEGER)""",
            "CREATE INDEX pf_state ON phone_files(state)",
            "CREATE TABLE item_vectors (item_id INTEGER PRIMARY KEY, src TEXT, v BLOB)",
            "CREATE TRIGGER items_vec_ad AFTER DELETE ON items BEGIN DELETE FROM item_vectors WHERE item_id = old.id; END",
        ),
        // v6 (16 Dec 2026, reel pipeline design): sealed frames and sound of tapped reels, read at night, and what was read
        6 to listOf(
            """CREATE TABLE media_queue (id INTEGER PRIMARY KEY, save_id INTEGER, kind TEXT, path TEXT, wrapped_key BLOB,
                seconds REAL, created INTEGER, attempts INTEGER DEFAULT 0)""",
            "CREATE INDEX mq_save ON media_queue(save_id)",
            "CREATE TABLE reel_reads (save_id INTEGER PRIMARY KEY, transcript TEXT, shown TEXT, said TEXT)",
        ),
    )

    /** Everything a fresh install runs: v1, then every migration. */
    val statements: List<String> get() = v1 + (2..VERSION).flatMap { migrations.getValue(it) }

    fun upgrade(from: Int, to: Int): List<String> = (from + 1..to).flatMap { migrations.getValue(it) }

    private val v1: List<String> = listOf(
        // observed reality
        """CREATE TABLE items (id INTEGER PRIMARY KEY, app TEXT NOT NULL, item_key TEXT NOT NULL UNIQUE,
            url TEXT, handle TEXT, title TEXT, card_text TEXT, text_alt TEXT, lang TEXT, first_seen INTEGER,
            last_seen INTEGER, times_seen INTEGER DEFAULT 1, vec_row INTEGER, label TEXT, is_ad INTEGER DEFAULT 0)""",
        "CREATE VIRTUAL TABLE items_fts USING fts5(title, card_text, text_alt, content='items', content_rowid='id')",
        // keep the full-text index in step with items (external-content FTS5)
        """CREATE TRIGGER items_ai AFTER INSERT ON items BEGIN
            INSERT INTO items_fts(rowid, title, card_text, text_alt) VALUES (new.id, new.title, new.card_text, new.text_alt); END""",
        """CREATE TRIGGER items_ad AFTER DELETE ON items BEGIN
            INSERT INTO items_fts(items_fts, rowid, title, card_text, text_alt) VALUES ('delete', old.id, old.title, old.card_text, old.text_alt); END""",
        """CREATE TRIGGER items_au AFTER UPDATE ON items BEGIN
            INSERT INTO items_fts(items_fts, rowid, title, card_text, text_alt) VALUES ('delete', old.id, old.title, old.card_text, old.text_alt);
            INSERT INTO items_fts(rowid, title, card_text, text_alt) VALUES (new.id, new.title, new.card_text, new.text_alt); END""",
        """CREATE TABLE events (id INTEGER PRIMARY KEY, ts INTEGER NOT NULL, app TEXT, surface TEXT, kind TEXT NOT NULL,
            item_id INTEGER REFERENCES items(id), dwell_ms INTEGER, weight REAL NOT NULL, topics TEXT, handles TEXT,
            lang TEXT, source TEXT NOT NULL, slot INTEGER)""",
        "CREATE INDEX ev_ts ON events(ts)",
        "CREATE INDEX ev_item ON events(item_id)",
        // explicit
        "CREATE TABLE saves (id INTEGER PRIMARY KEY, item_id INTEGER, shared_at INTEGER, status TEXT, kind TEXT, raw_ref TEXT)",
        "CREATE TABLE cards (save_id INTEGER PRIMARY KEY, schema_v INTEGER, json TEXT, quotes TEXT, grounded INTEGER)",
        // profile
        "CREATE TABLE interests (category TEXT, slot INTEGER, score REAL, updated INTEGER, PRIMARY KEY(category, slot))",
        "CREATE TABLE taste_clusters (id INTEGER PRIMARY KEY, name TEXT, centroid BLOB, w4 REAL, w45 REAL, w365 REAL, updated INTEGER)",
        "CREATE TABLE entities (id INTEGER PRIMARY KEY, kind TEXT, name TEXT, name_alt TEXT, apps TEXT, score REAL, last_seen INTEGER)",
        "CREATE TABLE model_state (name TEXT PRIMARY KEY, version INTEGER, blob BLOB, metrics TEXT, promoted_at INTEGER)",
        // Context Wallet layer 2
        """CREATE TABLE context_lines (id INTEGER PRIMARY KEY, family TEXT NOT NULL, text TEXT NOT NULL, text_alt TEXT,
            origin TEXT NOT NULL, locked INTEGER DEFAULT 0, private INTEGER DEFAULT 0, weight REAL, evidence TEXT, updated INTEGER)""",
        "CREATE TABLE context_tombstones (text_key TEXT PRIMARY KEY, deleted INTEGER)",
        "CREATE TABLE context_history (id INTEGER PRIMARY KEY, line_id INTEGER, before TEXT, after TEXT, ts INTEGER)",
        "CREATE TABLE rules (id INTEGER PRIMARY KEY, text TEXT, category TEXT, effect REAL)",
        // Context Wallet layer 3 (vault)
        """CREATE TABLE vault_cards (id INTEGER PRIMARY KEY, key TEXT UNIQUE, type TEXT, section TEXT, title TEXT, summary TEXT,
            holder TEXT, issuer TEXT, number_sealed BLOB, number_masked TEXT, amount TEXT, issue_date TEXT, expiry_date TEXT,
            due_date TEXT, score REAL, sources TEXT, status TEXT, confidence TEXT, evidence TEXT, filler TEXT, mine INTEGER,
            paid_at INTEGER)""",
        "CREATE TABLE vault_values (placeholder TEXT PRIMARY KEY, kind TEXT, value_sealed BLOB, masked TEXT, card_id INTEGER)",
        "CREATE TABLE card_checked (source_hash TEXT PRIMARY KEY, ts INTEGER, reason TEXT)",
        "CREATE TABLE card_labels (id INTEGER PRIMARY KEY, card_id INTEGER, verdict TEXT, prior_status TEXT, ts INTEGER)",
        // Context trees
        "CREATE TABLE trees (id TEXT PRIMARY KEY, title TEXT, purpose TEXT, created INTEGER, updated INTEGER, origin TEXT, settings TEXT)",
        """CREATE TABLE tree_dots (id INTEGER PRIMARY KEY, tree TEXT, kind TEXT, ref TEXT, uid TEXT, title TEXT, text TEXT,
            gist TEXT, quote TEXT, at INTEGER, added_by TEXT, vec BLOB, meta TEXT, branch INTEGER, UNIQUE(tree, uid))""",
        """CREATE TABLE tree_links (tree TEXT, a INTEGER, b INTEGER, kind TEXT, reason TEXT, strength REAL, z REAL,
            named_by TEXT, PRIMARY KEY(tree, a, b))""",
        "CREATE TABLE tree_readings (id INTEGER PRIMARY KEY, tree TEXT, json TEXT, signature TEXT, by TEXT, created INTEGER)",
        // Action tasks
        """CREATE TABLE tasks (id TEXT PRIMARY KEY, goal TEXT, recipe TEXT, autonomy TEXT, spend_limit TEXT, state TEXT,
            next_line TEXT, ground TEXT, counters TEXT, key_wrapped BLOB, created INTEGER, updated INTEGER)""",
        """CREATE TABLE task_steps (task TEXT, id TEXT, kind TEXT, effect TEXT, title TEXT, after TEXT, needs TEXT, state TEXT,
            tool TEXT, args_sealed BLOB, result TEXT, tries INTEGER DEFAULT 0, next_at INTEGER, PRIMARY KEY(task, id))""",
        """CREATE TABLE task_questions (task TEXT, id TEXT, type TEXT, text TEXT, options TEXT, suggested TEXT, critical INTEGER,
            answer TEXT, answered_by TEXT, asked_at INTEGER, PRIMARY KEY(task, id))""",
        "CREATE TABLE task_approvals (id INTEGER PRIMARY KEY, task TEXT, step TEXT, card TEXT, state TEXT, expires INTEGER, ts INTEGER)",
        """CREATE TABLE outside_log (id INTEGER PRIMARY KEY, task TEXT, ts INTEGER, kind TEXT, target TEXT, detail_sealed BLOB,
            prev_hash BLOB, hash BLOB)""",
        // consent
        """CREATE TABLE consent_log (id INTEGER PRIMARY KEY, purpose TEXT, action TEXT, notice_version INTEGER, ts INTEGER,
            prev_hash BLOB, hash BLOB)""",
        // output and feedback
        """CREATE TABLE feed_items (id INTEGER PRIMARY KEY, url TEXT UNIQUE, source TEXT, category TEXT, title TEXT, summary TEXT,
            published INTEGER, vec_row INTEGER, base_score REAL, reasons TEXT, shown INTEGER DEFAULT 0, fetched INTEGER)""",
        "CREATE TABLE feedback (id INTEGER PRIMARY KEY, target_kind TEXT, target_id INTEGER, action TEXT, ts INTEGER, slot INTEGER)",
        // machinery
        """CREATE TABLE frame_queue (id INTEGER PRIMARY KEY, item_id INTEGER, path TEXT, wrapped_key BLOB, created INTEGER,
            attempts INTEGER DEFAULT 0)""",
        """CREATE TABLE jobs (id INTEGER PRIMARY KEY, kind TEXT, ref_id INTEGER, priority INTEGER, state TEXT,
            attempts INTEGER DEFAULT 0, next_at INTEGER, last_error TEXT, UNIQUE(kind, ref_id))""",
        "CREATE TABLE health (day INTEGER, key TEXT, value REAL, PRIMARY KEY(day, key))",
    )
}
