# Schemaline features

What Schemaline 0.1.0 does, area by area. [The README](../README.md) covers building it, connecting and the tests.

## Connecting

| Feature | Details |
| --- | --- |
| Devices | Phones and tablets with Android 8 or later |
| Way to the server | Directly, with a client of its own for SQL Server's network protocol (TDS). Nothing stands in between |
| Sign-in | SQL logins |
| Encryption | Always (the default), strict (SQL Server 2022 and later), or only the sign-in. TLS 1.2 is needed |
| Certificates | An unknown certificate is shown, and you can trust just that one. Trusting any, or a certificate with another name, can be set for a server |
| Address | A name or an IP address, with a port or a named instance. A connection string pasted into the Server field fills in the form |
| Options | Database, time to wait, only read |
| Saved servers | In groups with colours |
| Remembered password | Encrypted with a key from the phone's keystore; not part of a backup |
| Expired password | The app asks for a new one and sets it |
| Lost connection | The app connects again and says that temporary tables are gone. If a transaction was open, the script does not run |

## Browsing

| Feature | Details |
| --- | --- |
| Server | Databases, logins, roles, credentials, audits, linked servers, endpoints, triggers, messages |
| Database | Tables, views, procedures, functions, synonyms, types, sequences, assemblies, triggers |
| Security, storage, Service Broker, external resources | One list each |
| A table on one page | Columns, keys, constraints, indexes, triggers, statistics |
| Search | Objects by a part of their name, all or of one kind |
| Rows of a table | The first 1,000, or a page to edit them |
| Scripts | To create, change, delete and run. Tables come with their keys, defaults, checks and indexes; partitions, compression and temporal tables are not in the script. Tables of a graph have no script |
| Overview of the server | Version, edition, computer, system; databases with size, state and last backup. What the server does not tell is left out |
| Overview of a database | Recovery model, backups, compatibility, owner, largest tables, slowest queries (these need Query Store) |

## Queries

| Feature | Details |
| --- | --- |
| Run | Everything, the marked part or the current statement. Stop ends it |
| `GO` | Also with a number |
| Server and database | Can be changed for each query. `USE` works, too |
| Editor | Colours, line numbers, and suggestions that know tables, columns, aliases, variables and what the script itself makes |
| Check for mistakes | Asks the server without running the script. A message leads to its line |
| Tidy up | One style, without options |
| Snippets | 21 |
| Unsaved scripts | Survive a restart of the app |
| Files | Through the phone's file picker, also from other apps. Up to 2 MB, notebooks up to 16 MB (less on phones with little memory). Saving asks before it replaces a newer version, and always writes UTF-8 with plain line ends (LF) |

## Results

| Feature | Details |
| --- | --- |
| Results, messages, chart, plan | A run keeps its first 100 results, 100 plans and 5,000 messages, and says how many it left out. It ends at 10 million rows |
| Errors | A red line above the results, the chart and the plan leads to the messages |
| Large results | Kept on the phone's storage until the query is closed |
| Longest value | 4 MB. The app says when something was cut |
| Sort and filter | Up to 50,000 rows |
| Sum, average, count, different values, NULLs, smallest, largest | Of the marked cells or of a whole column |
| JSON and XML | Shown with line breaks |
| Copy | With and without the names of the columns |
| CSV, Excel, JSON, XML, Markdown | Saved or shared. Numbers stay numbers in Excel |

## Charts

| Feature | Details |
| --- | --- |
| Kinds | Bars, columns, line, over time, points, pie, ring, one number |
| Rows drawn | The first 300 |
| More than 8 parts in a pie | The small ones become "Everything else" |
| Reading values | By touch |
| Lower end of the axis | Bars and columns start from zero. For lines and points you can choose |
| As a picture | Saved or shared |

## Editing rows

| Feature | Details |
| --- | --- |
| Rows at once | 200, 1,000 or 10,000, with a condition and an order |
| Change, add, delete | Each row is a form with the types of its columns |
| When a row is written | When you tap Save. Leaving without saving asks first |
| Tables without a key | Shown, but only to read |
| Changes of others meanwhile | Only the changed columns are written, and a deleted row is reported |

## Notebooks

| Feature | Details |
| --- | --- |
| Files | `.ipynb`, with SQL, text and results. What the app does not know stays in the file |
| Run | A cell, all, or from here on. A run stops at an error |
| Cells | Add, move, delete, turn into the other kind |
| Chart | From a result |
| Rows of a result in the file | Up to 1,000, fewer when they are long. The notebook says how many it left out |

## Execution plans

| Feature | Details |
| --- | --- |
| Plans | Estimated and actual |
| Diagram | With zoom, and facts about each step |
| Steps | Also as a list by their cost |
| Missing index | With a script to make it |
| `.sqlplan` files | Open and save |

## Not included

- **Connecting:** Windows and Microsoft Entra accounts, and options such as pooling, packet size and Always Encrypted.
- **Browsing:** dialogs to create, rename and delete objects, and a table designer. Scripts and snippets do that work.
- **Queries:** error marks while typing, `SET` options as settings, SQLCMD mode, a list of earlier queries.
- **Results and charts:** other separators for CSV, names of the axes, a place for the legend, limits of the axis,
  dashboards.
- **Notebooks:** Python and other languages, parameters. Tables, pictures and HTML in text cells are shown as they are
  written.
- **Execution plans:** a tree, a search, a comparison of two plans.
- **Around the server:** Agent jobs, Profiler, backup and restore, Query Store reports, schema comparison.

A query runs as long as Android keeps the app alive. It usually does for minutes when you switch to another app, but
it gives no promise.
