package app.schemaline.data

import androidx.annotation.StringRes
import app.schemaline.R
import app.schemaline.sql.quote
import app.schemaline.tds.Connection
import app.schemaline.tds.SqlError
import java.io.IOException

/** What a thing on the server is, for its icon and for what can be done with it. */
enum class What {
    TABLE, VIEW, PROCEDURE, FUNCTION, TRIGGER, SYNONYM, TYPE, SEQUENCE, COLUMN, KEY, CONSTRAINT, INDEX, STATISTICS, USER, ROLE, SCHEMA, SECRET, FILE, OTHER;

    /** Whether it has rows. */
    val rows get() = this == TABLE || this == VIEW

    /** Whether the server keeps the script that made it. */
    val module get() = this == VIEW || this == PROCEDURE || this == FUNCTION || this == TRIGGER
}

/** One entry of a folder. [note] is the most important fact about it, in the words of SQL Server. */
data class Thing(val what: What, val id: Int, val schema: String, val name: String, val note: String = "", val mark: String = "") {
    val label get() = if (schema.isEmpty()) name else "$schema.$name"
    val quoted get() = if (schema.isEmpty()) quote(name) else quote(schema) + "." + quote(name)
}

/** Somebody has deleted the thing since the list was read. */
class ThingGone : IOException()

/** What the server knows about a thing, which is nothing when the thing is gone. */
fun <T> List<T>.orGone() = ifEmpty { throw ThingGone() }

/**
 * A folder of the server or of a database. The query gives id, schema, name, note and mark. [since] is the first
 * version of SQL Server that has such things.
 */
enum class Folder(@StringRes val title: Int, val what: What, val since: Int, val sql: String) {
    TABLES(
        R.string.tables, What.TABLE, 0,
        """
        SELECT t.object_id, s.name, t.name, CONVERT(varchar(20), p.rows), CASE WHEN t.is_ms_shipped = 1 THEN 'system' ELSE '' END
        FROM sys.tables AS t JOIN sys.schemas AS s ON s.schema_id = t.schema_id
        LEFT JOIN (SELECT object_id, SUM(rows) AS rows FROM sys.partitions WHERE index_id IN (0, 1) GROUP BY object_id) AS p ON p.object_id = t.object_id
        ORDER BY t.is_ms_shipped, s.name, t.name
        """,
    ),
    VIEWS(R.string.views, What.VIEW, 0, objects("'V'")),
    PROCEDURES(R.string.procedures, What.PROCEDURE, 0, objects("'P', 'PC', 'X'")),
    FUNCTIONS(R.string.functions, What.FUNCTION, 0, objects("'FN', 'FS', 'IF', 'TF', 'FT', 'AF'")),
    TRIGGERS(R.string.database_triggers, What.TRIGGER, 0, "SELECT object_id, '', name, CASE WHEN is_disabled = 1 THEN 'disabled' ELSE '' END FROM sys.triggers WHERE parent_class = 0 ORDER BY name"),
    SYNONYMS(R.string.synonyms, What.SYNONYM, 0, "SELECT object_id, SCHEMA_NAME(schema_id), name, base_object_name FROM sys.synonyms ORDER BY 2, 3"),
    TYPES(
        R.string.types, What.TYPE, 0,
        """
        SELECT c.user_type_id, SCHEMA_NAME(c.schema_id), c.name, CASE WHEN c.is_table_type = 1 THEN 'table' ELSE TYPE_NAME(c.system_type_id) END, CASE WHEN c.is_table_type = 1 THEN 'table' ELSE '' END
        FROM sys.types AS c WHERE c.is_user_defined = 1
        UNION ALL SELECT xml_collection_id, SCHEMA_NAME(schema_id), name, 'xml schema collection', 'xml' FROM sys.xml_schema_collections WHERE xml_collection_id > 1
        ORDER BY 2, 3
        """,
    ),
    SEQUENCES(R.string.sequences, What.SEQUENCE, 0, "SELECT object_id, SCHEMA_NAME(schema_id), name, TYPE_NAME(user_type_id) + ', ' + CONVERT(varchar(40), current_value) FROM sys.sequences ORDER BY 2, 3"),
    ASSEMBLIES(R.string.assemblies, What.OTHER, 0, "SELECT assembly_id, '', name, clr_name FROM sys.assemblies WHERE is_user_defined = 1 ORDER BY name"),
    SYSTEM_VIEWS(R.string.system_views, What.VIEW, 0, "SELECT object_id, SCHEMA_NAME(schema_id), name, '', 'system' FROM sys.system_views ORDER BY 2, 3"),
    USERS(R.string.users, What.USER, 0, "SELECT principal_id, '', name, LOWER(REPLACE(type_desc, '_', ' ')) COLLATE DATABASE_DEFAULT + ISNULL(', ' + default_schema_name, '') FROM sys.database_principals WHERE type NOT IN ('R', 'A') ORDER BY name"),
    ROLES(R.string.roles, What.ROLE, 0, "SELECT principal_id, '', name, CASE WHEN type = 'A' THEN 'application role' WHEN is_fixed_role = 1 THEN 'fixed' ELSE '' END FROM sys.database_principals WHERE type IN ('R', 'A') ORDER BY is_fixed_role, name"),
    SCHEMAS(R.string.schemas, What.SCHEMA, 0, "SELECT schema_id, '', name, USER_NAME(principal_id) FROM sys.schemas ORDER BY CASE WHEN schema_id BETWEEN 2 AND 4 OR schema_id >= 16384 THEN 1 ELSE 0 END, name"),
    SECRETS(
        R.string.keys_and_certificates, What.SECRET, 0,
        """
        SELECT certificate_id, '', name, 'certificate, ' + CONVERT(varchar(10), expiry_date, 120) FROM sys.certificates
        UNION ALL SELECT symmetric_key_id, '', name, 'symmetric key, ' + algorithm_desc COLLATE DATABASE_DEFAULT FROM sys.symmetric_keys
        UNION ALL SELECT asymmetric_key_id, '', name, 'asymmetric key, ' + algorithm_desc COLLATE DATABASE_DEFAULT FROM sys.asymmetric_keys
        ORDER BY 3
        """,
    ),
    POLICIES(R.string.security_policies, What.OTHER, 13, "SELECT object_id, SCHEMA_NAME(schema_id), name, CASE WHEN is_enabled = 1 THEN 'on' ELSE 'off' END FROM sys.security_policies ORDER BY 2, 3"),
    DATABASE_AUDITS(R.string.audit_specifications, What.OTHER, 0, "SELECT database_specification_id, '', name, CASE WHEN is_state_enabled = 1 THEN 'on' ELSE 'off' END FROM sys.database_audit_specifications ORDER BY name"),
    FILES(
        R.string.files, What.FILE, 0,
        """
        SELECT f.file_id, '', f.name, CONVERT(varchar(20), CONVERT(decimal(18, 1), f.size / 128.0)) + ' MB, ' + ISNULL(g.name, 'log'), f.physical_name
        FROM sys.database_files AS f LEFT JOIN sys.filegroups AS g ON g.data_space_id = f.data_space_id ORDER BY f.type, f.file_id
        """,
    ),
    PARTITIONS(
        R.string.partitions, What.OTHER, 0,
        """
        SELECT function_id, '', name, 'function, ' + CONVERT(varchar(10), fanout) + ' partitions' FROM sys.partition_functions
        UNION ALL SELECT s.data_space_id, '', s.name, 'scheme of ' + f.name FROM sys.partition_schemes AS s JOIN sys.partition_functions AS f ON f.function_id = s.function_id ORDER BY 3
        """,
    ),
    FULL_TEXT(R.string.full_text_catalogs, What.OTHER, 0, "SELECT fulltext_catalog_id, '', name, CASE WHEN is_default = 1 THEN 'default' ELSE '' END FROM sys.fulltext_catalogs ORDER BY name"),
    BROKER(
        R.string.service_broker, What.OTHER, 0,
        """
        SELECT object_id, SCHEMA_NAME(schema_id), name, 'queue' FROM sys.service_queues WHERE is_ms_shipped = 0
        UNION ALL SELECT service_id, '', name COLLATE DATABASE_DEFAULT, 'service' FROM sys.services WHERE service_id > 65535
        UNION ALL SELECT service_contract_id, '', name COLLATE DATABASE_DEFAULT, 'contract' FROM sys.service_contracts WHERE service_contract_id > 65535
        UNION ALL SELECT message_type_id, '', name COLLATE DATABASE_DEFAULT, 'message type' FROM sys.service_message_types WHERE message_type_id > 65535
        UNION ALL SELECT route_id, '', name, 'route' FROM sys.routes WHERE route_id > 65535
        ORDER BY 4, 3
        """,
    ),
    EXTERNAL(
        R.string.external_resources, What.OTHER, 13,
        """
        SELECT data_source_id, '', name, 'data source, ' + location COLLATE DATABASE_DEFAULT FROM sys.external_data_sources
        UNION ALL SELECT file_format_id, '', name, 'file format, ' + format_type COLLATE DATABASE_DEFAULT FROM sys.external_file_formats ORDER BY 3
        """,
    ),

    LOGINS(R.string.logins, What.USER, 0, "SELECT principal_id, '', name, LOWER(REPLACE(type_desc, '_', ' ')) COLLATE DATABASE_DEFAULT + CASE WHEN is_disabled = 1 THEN ', disabled' ELSE '' END FROM sys.server_principals WHERE type <> 'R' ORDER BY name"),
    SERVER_ROLES(R.string.server_roles, What.ROLE, 0, "SELECT principal_id, '', name, CASE WHEN is_fixed_role = 1 THEN 'fixed' ELSE '' END FROM sys.server_principals WHERE type = 'R' ORDER BY is_fixed_role, name"),
    CREDENTIALS(R.string.credentials, What.SECRET, 0, "SELECT credential_id, '', name, credential_identity FROM sys.credentials ORDER BY name"),
    AUDITS(
        R.string.audits, What.OTHER, 0,
        """
        SELECT audit_id, '', name, 'audit, ' + LOWER(type_desc) COLLATE DATABASE_DEFAULT + CASE WHEN is_state_enabled = 1 THEN ', on' ELSE ', off' END FROM sys.server_audits
        UNION ALL SELECT server_specification_id, '', name, 'specification' + CASE WHEN is_state_enabled = 1 THEN ', on' ELSE ', off' END FROM sys.server_audit_specifications ORDER BY 3
        """,
    ),
    LINKED_SERVERS(R.string.linked_servers, What.OTHER, 0, "SELECT server_id, '', name, provider + ISNULL(', ' + data_source, '') FROM sys.servers WHERE is_linked = 1 ORDER BY name"),
    ENDPOINTS(R.string.endpoints, What.OTHER, 0, "SELECT endpoint_id, '', name, LOWER(type_desc) COLLATE DATABASE_DEFAULT + ', ' + LOWER(state_desc) COLLATE DATABASE_DEFAULT FROM sys.endpoints ORDER BY endpoint_id"),
    SERVER_TRIGGERS(R.string.server_triggers, What.OTHER, 0, "SELECT object_id, '', name, CASE WHEN is_disabled = 1 THEN 'disabled' ELSE '' END FROM sys.server_triggers ORDER BY name"),
    ERROR_MESSAGES(R.string.error_messages, What.OTHER, 0, "SELECT message_id, '', CONVERT(varchar(10), message_id), text FROM sys.messages WHERE message_id > 50000 ORDER BY message_id, language_id"),
    ;

    companion object {
        /** How the folders are arranged: the ones that people use most stand alone, and the others under a heading. */
        val DATABASE = listOf(
            R.string.objects to listOf(TABLES, VIEWS, PROCEDURES, FUNCTIONS),
            R.string.more_objects to listOf(SYNONYMS, SEQUENCES, TYPES, TRIGGERS, ASSEMBLIES, SYSTEM_VIEWS),
            R.string.security to listOf(USERS, ROLES, SCHEMAS, SECRETS, POLICIES, DATABASE_AUDITS),
            R.string.storage to listOf(FILES, PARTITIONS, FULL_TEXT, BROKER, EXTERNAL),
        )
        val SERVER = listOf(
            R.string.security to listOf(LOGINS, SERVER_ROLES, CREDENTIALS, AUDITS),
            R.string.server_objects to listOf(LINKED_SERVERS, ENDPOINTS, SERVER_TRIGGERS, ERROR_MESSAGES),
        )
    }
}

private fun objects(types: String) = """
    SELECT object_id, SCHEMA_NAME(schema_id), name,
        CASE type WHEN 'FN' THEN 'scalar' WHEN 'IF' THEN 'table-valued' WHEN 'TF' THEN 'table-valued' WHEN 'AF' THEN 'aggregate' WHEN 'FS' THEN 'scalar, CLR' WHEN 'FT' THEN 'table-valued, CLR' WHEN 'PC' THEN 'CLR' WHEN 'X' THEN 'extended' ELSE '' END,
        CASE WHEN is_ms_shipped = 1 THEN 'system' ELSE '' END
    FROM sys.objects WHERE type IN ($types) ORDER BY is_ms_shipped, 2, 3
"""

/** The type of a column or parameter `c` as people write it. Needs its row of sys.types as `t`. */
internal const val TYPE = """
    CASE WHEN t.is_user_defined = 1 THEN QUOTENAME(SCHEMA_NAME(t.schema_id)) + '.' + QUOTENAME(t.name) ELSE t.name + CASE
        WHEN t.name IN ('varchar', 'char', 'varbinary', 'binary') THEN '(' + IIF(c.max_length = -1, 'max', CONVERT(varchar(10), c.max_length)) + ')'
        WHEN t.name IN ('nvarchar', 'nchar') THEN '(' + IIF(c.max_length = -1, 'max', CONVERT(varchar(10), c.max_length / 2)) + ')'
        WHEN t.name IN ('decimal', 'numeric') THEN '(' + CONVERT(varchar(10), c.precision) + ', ' + CONVERT(varchar(10), c.scale) + ')'
        WHEN t.name IN ('datetime2', 'datetimeoffset', 'time') THEN '(' + CONVERT(varchar(10), c.scale) + ')'
        WHEN t.name = 'vector' THEN '(' + CONVERT(varchar(10), (c.max_length - 8) / 4) + ')'
        ELSE '' END END"""

fun Connection.list(folder: Folder) = if (major < folder.since) emptyList() else things(folder.what, folder.sql)

private fun Connection.things(what: What, sql: String, vararg values: String) =
    rows(sql, *values).map { Thing(what, it[0]?.toInt() ?: 0, it[1].orEmpty(), it[2].orEmpty(), it[3].orEmpty(), it.getOrNull(4).orEmpty()) }

/** Whether the server keeps the column `c` for itself, as it does in the tables of a graph. Nobody else can read it. */
internal const val INTERNAL = "(ISNULL(COLUMNPROPERTY(c.object_id, c.name, 'IsHidden'), 0) = 1 AND ISNULL(COLUMNPROPERTY(c.object_id, c.name, 'GeneratedAlwaysType'), 0) = 0)"

/** The columns of a table or view. The mark has a P for the primary key, F for a foreign key, I for identity and C for computed. */
fun Connection.columns(id: Int) = things(
    What.COLUMN,
    """
    SELECT c.column_id, '', c.name, $TYPE + CASE WHEN c.is_nullable = 1 THEN ', null' ELSE ', not null' END,
        CASE WHEN EXISTS (SELECT 1 FROM sys.index_columns AS ic JOIN sys.indexes AS i ON i.object_id = ic.object_id AND i.index_id = ic.index_id
            WHERE i.is_primary_key = 1 AND ic.object_id = c.object_id AND ic.column_id = c.column_id) THEN 'P' ELSE '' END
        + CASE WHEN EXISTS (SELECT 1 FROM sys.foreign_key_columns AS f WHERE f.parent_object_id = c.object_id AND f.parent_column_id = c.column_id) THEN 'F' ELSE '' END
        + CASE WHEN c.is_identity = 1 THEN 'I' ELSE '' END + CASE WHEN c.is_computed = 1 THEN 'C' ELSE '' END
    FROM sys.all_columns AS c JOIN sys.types AS t ON t.user_type_id = c.user_type_id WHERE c.object_id = CONVERT(int, @p1) AND NOT $INTERNAL ORDER BY c.column_id
    """,
    "$id",
)

/** Leaves out the columns `ic` that the server has added to an index, because the table is split by them. */
internal const val CHOSEN = "NOT (ic.key_ordinal = 0 AND ic.is_included_column = 0 AND ic.partition_ordinal > 0)"

/** The names of the columns of an index or key `i`, in its order. */
private fun columnsOf(filter: String) = """
    STUFF((SELECT ', ' + c.name + CASE WHEN ic.is_descending_key = 1 THEN ' desc' ELSE '' END FROM sys.index_columns AS ic
        JOIN sys.columns AS c ON c.object_id = ic.object_id AND c.column_id = ic.column_id
        WHERE ic.object_id = i.object_id AND ic.index_id = i.index_id AND $filter AND $CHOSEN ORDER BY ic.key_ordinal, ic.index_column_id FOR XML PATH(''), TYPE).value('.', 'nvarchar(max)'), 1, 2, '')"""

fun Connection.keys(id: Int) = things(
    What.KEY,
    """
    SELECT i.index_id, '', i.name, CASE WHEN i.is_primary_key = 1 THEN 'primary key: ' ELSE 'unique: ' END + ${columnsOf("ic.is_included_column = 0")}
    FROM sys.indexes AS i WHERE i.object_id = CONVERT(int, @p1) AND (i.is_primary_key = 1 OR i.is_unique_constraint = 1)
    UNION ALL
    SELECT f.object_id, '', f.name, 'foreign key: ' + STUFF((SELECT ', ' + COL_NAME(fc.parent_object_id, fc.parent_column_id) FROM sys.foreign_key_columns AS fc
        WHERE fc.constraint_object_id = f.object_id ORDER BY fc.constraint_column_id FOR XML PATH(''), TYPE).value('.', 'nvarchar(max)'), 1, 2, '')
        + N' → ' + OBJECT_SCHEMA_NAME(f.referenced_object_id) + '.' + OBJECT_NAME(f.referenced_object_id)
    FROM sys.foreign_keys AS f WHERE f.parent_object_id = CONVERT(int, @p1) ORDER BY 4 DESC
    """,
    "$id",
)

fun Connection.constraints(id: Int) = things(
    What.CONSTRAINT,
    """
    SELECT object_id, '', name, 'check: ' + definition FROM sys.check_constraints WHERE parent_object_id = CONVERT(int, @p1)
    UNION ALL SELECT object_id, '', name, 'default of ' + COL_NAME(parent_object_id, parent_column_id) + ': ' + definition FROM sys.default_constraints WHERE parent_object_id = CONVERT(int, @p1)
    ORDER BY 4
    """,
    "$id",
)

fun Connection.indexes(id: Int) = things(
    What.INDEX,
    """
    SELECT i.index_id, '', i.name, CASE WHEN i.is_unique = 1 THEN 'unique ' ELSE '' END + LOWER(i.type_desc) COLLATE DATABASE_DEFAULT + ISNULL(': ' + ${columnsOf("ic.is_included_column = 0")}, '')
        + ISNULL(' + ' + ${columnsOf("ic.is_included_column = 1")}, '') + ISNULL(' where ' + i.filter_definition, '') + CASE WHEN i.is_disabled = 1 THEN ', disabled' ELSE '' END
    FROM sys.indexes AS i WHERE i.object_id = CONVERT(int, @p1) AND i.type > 0 ORDER BY i.index_id
    """,
    "$id",
)

fun Connection.triggers(id: Int) =
    things(What.TRIGGER, "SELECT object_id, OBJECT_SCHEMA_NAME(object_id), name, CASE WHEN is_disabled = 1 THEN 'disabled' ELSE '' END FROM sys.triggers WHERE parent_id = CONVERT(int, @p1) ORDER BY name", "$id")

fun Connection.statistics(id: Int) = things(
    What.STATISTICS,
    """
    SELECT s.stats_id, '', s.name, ISNULL(CONVERT(varchar(16), STATS_DATE(s.object_id, s.stats_id), 120), '') FROM sys.stats AS s
    WHERE s.object_id = CONVERT(int, @p1) ORDER BY s.stats_id
    """,
    "$id",
)

/** The parameters of a procedure or function; the mark says when one gives something back. */
fun Connection.parameters(id: Int) = things(
    What.COLUMN,
    """
    SELECT c.parameter_id, '', c.name, $TYPE, CASE WHEN c.is_output = 1 THEN 'output' ELSE '' END
    FROM sys.parameters AS c JOIN sys.types AS t ON t.user_type_id = c.user_type_id WHERE c.object_id = CONVERT(int, @p1) ORDER BY c.parameter_id
    """,
    "$id",
)

/** Looks for objects by a part of their name. */
fun Connection.search(text: String, folder: Folder?): List<Thing> {
    val types = mapOf(
        "U" to What.TABLE, "V" to What.VIEW, "P" to What.PROCEDURE, "PC" to What.PROCEDURE, "FN" to What.FUNCTION, "IF" to What.FUNCTION, "TF" to What.FUNCTION,
        "AF" to What.FUNCTION, "FS" to What.FUNCTION, "FT" to What.FUNCTION, "SN" to What.SYNONYM, "SO" to What.SEQUENCE,
    ).filterValues { folder == null || it == folder.what }
    val pattern = "%" + text.replace("[", "[[]").replace("%", "[%]").replace("_", "[_]") + "%"
    return rows(
        """
        SELECT TOP (500) object_id, SCHEMA_NAME(schema_id), name, RTRIM(type) FROM sys.objects
        WHERE is_ms_shipped = 0 AND type IN (${types.keys.joinToString { "'$it'" }}) AND SCHEMA_NAME(schema_id) + '.' + name COLLATE Latin1_General_100_CI_AI LIKE @p1 ORDER BY 2, 3
        """,
        pattern,
    ).map { Thing(types.getValue(it[3]!!), it[0]!!.toInt(), it[1]!!, it[2]!!) }
}

/** How many things the folders hold that people open most. */
fun Connection.counts(): Map<Folder, Int> {
    val byType = rows("SELECT RTRIM(type), COUNT(*) FROM sys.objects WHERE type IN ('U', 'V', 'P', 'PC', 'X', 'FN', 'FS', 'IF', 'TF', 'FT', 'AF') GROUP BY type").associate { it[0]!! to it[1]!!.toInt() }
    fun of(vararg types: String) = types.sumOf { byType[it] ?: 0 }
    return mapOf(Folder.TABLES to of("U"), Folder.VIEWS to of("V"), Folder.PROCEDURES to of("P", "PC", "X"), Folder.FUNCTIONS to of("FN", "FS", "IF", "TF", "FT", "AF"))
}

/** What the server says about itself: a label for each fact. */
fun Connection.about(): List<Pair<Int, String>> {
    val facts = rows(
        """
        SELECT CONVERT(nvarchar(200), SERVERPROPERTY('ServerName')), CONVERT(nvarchar(200), SERVERPROPERTY('Edition')),
            CONVERT(nvarchar(50), SERVERPROPERTY('ProductVersion')) + ISNULL(' ' + CONVERT(nvarchar(50), SERVERPROPERTY('ProductLevel')), '') + ISNULL(' ' + CONVERT(nvarchar(50), SERVERPROPERTY('ProductUpdateLevel')), ''),
            CONVERT(nvarchar(200), SERVERPROPERTY('MachineName')), CONVERT(nvarchar(200), SERVERPROPERTY('Collation'))
        """,
    )[0]
    val system = unlessRefused { rows("SELECT host_distribution + ' ' + host_release FROM sys.dm_os_host_info") }?.firstOrNull()?.get(0)
    return listOf(R.string.computer to (facts[3] ?: facts[0]), R.string.edition to facts[1], R.string.version to facts[2], R.string.operating_system to system, R.string.collation to facts[4])
        .mapNotNull { (label, value) -> value?.let { label to it.trim() } }
}

class Database(
    val name: String, val state: String, val system: Boolean, val recovery: String, val level: String, val owner: String, val created: String,
    var megabytes: Double? = null,
    /** When it was saved last: empty for never, and null when the server does not tell. */
    var backup: String? = null, var logBackup: String? = null,
    /** How old [backup] is on the clock of the server, in minutes. */
    var backupAge: Int? = null,
) {
    val online get() = state == "ONLINE"
}

fun Connection.databases(): List<Database> {
    val all = rows("SELECT name, state_desc, CASE WHEN database_id <= 4 THEN 1 ELSE 0 END, recovery_model_desc, compatibility_level, ISNULL(SUSER_SNAME(owner_sid), ''), CONVERT(varchar(16), create_date, 120) FROM sys.databases ORDER BY 3, name")
        .map { Database(it[0]!!, it[1].orEmpty(), it[2] == "1", it[3].orEmpty(), it[4].orEmpty(), it[5].orEmpty(), it[6].orEmpty()) }
    val byName = all.associateBy { it.name }
    // Both need more rights than the list itself, and Azure has neither.
    unlessRefused { rows("SELECT DB_NAME(database_id), SUM(CONVERT(float, size)) / 128 FROM sys.master_files GROUP BY database_id") }
        ?.forEach { byName[it[0]]?.megabytes = it[1]?.toDouble() }
    unlessRefused { rows("SELECT database_name, type, CONVERT(varchar(16), MAX(backup_finish_date), 120), DATEDIFF(minute, MAX(backup_finish_date), GETDATE()) FROM msdb.dbo.backupset WHERE type IN ('D', 'I', 'L') GROUP BY database_name, type") }?.let { backups ->
        for (database in all) {
            database.backup = ""
            database.logBackup = ""
        }
        for ((name, type, at, age) in backups) {
            val database = byName[name]
            if (database == null || at == null) continue
            if (type == "L") database.logBackup = at else if (at > database.backup.orEmpty()) {
                database.backup = at
                database.backupAge = age?.toInt()
            }
        }
    }
    return all
}

/** For facts that are only nice to have: null when the server refuses them to this user, or does not have them. */
fun <T> unlessRefused(work: () -> T): T? = try {
    work()
} catch (_: SqlError) {
    null
}

/** The largest tables with their megabytes. */
fun Connection.largest() = rows(
    """
    SELECT TOP (10) s.name + '.' + t.name, SUM(p.reserved_page_count) / 128.0 FROM sys.dm_db_partition_stats AS p
    JOIN sys.tables AS t ON t.object_id = p.object_id JOIN sys.schemas AS s ON s.schema_id = t.schema_id GROUP BY s.name, t.name ORDER BY 2 DESC, 1
    """,
).map { it[0]!! to it[1]!!.toDouble() }

/** A query that took long on average in the last week, as the Query Store of the database remembers it. */
class Slow(val sql: String, val milliseconds: Double, val times: Long)

fun Connection.slowest() = rows(
    """
    SELECT TOP (5) MAX(t.query_sql_text), SUM(r.avg_duration * r.count_executions) / SUM(r.count_executions) / 1000, SUM(r.count_executions)
    FROM sys.query_store_runtime_stats AS r JOIN sys.query_store_plan AS p ON p.plan_id = r.plan_id JOIN sys.query_store_query AS q ON q.query_id = p.query_id
    JOIN sys.query_store_query_text AS t ON t.query_text_id = q.query_text_id
    WHERE r.last_execution_time > DATEADD(day, -7, SYSUTCDATETIME()) AND q.is_internal_query = 0 GROUP BY q.query_id ORDER BY 2 DESC
    """,
).map { Slow(it[0]!!, it[1]!!.toDouble(), it[2]!!.toLong()) }
