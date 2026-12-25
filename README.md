# Schemaline

Work with SQL Server from a phone or a tablet: browse databases, write and run queries, look at the results as
rows, charts or plans, edit rows and use notebooks. It is written in Kotlin with Jetpack Compose and runs on
Android 8 and later. The app speaks to the server directly. Nothing else has to be installed, and nothing passes
through anyone else.

[docs/feature.md](docs/feature.md) lists what it can do, area by area, and what it leaves out.

| A database | A query | A chart | An execution plan |
| --- | --- | --- | --- |
| ![The objects of a database](docs/database.png) | ![A script with colours and suggestions](docs/query.png) | ![A chart of a result](docs/chart.png) | ![The steps of a plan with their cost](docs/plan.png) |

![On a tablet: servers, script and results side by side](docs/tablet.png)

## Start

You need JDK 17 and the Android SDK (platform 37.1). On this computer both are in `~/development`:

```bash
export JAVA_HOME=~/development/jdk-17 ANDROID_HOME=~/development/android-sdk
./gradlew :app:assembleRelease                 # app/build/outputs/apk/release/app-release.apk
$ANDROID_HOME/platform-tools/adb install -r app/build/outputs/apk/release/app-release.apk
```

The release APK is signed with this computer's debug key. That is fine for your own phones; a store needs its own
key.

## Connect

Tap **Add server** and fill in the address, the user and the password. A connection string can be pasted into the
Server field.

The server must:

- accept **TCP/IP** connections (in Windows: SQL Server Configuration Manager → Network Configuration). A
  container does so already;
- allow **SQL logins** ("SQL Server and Windows Authentication mode"). Windows and Microsoft Entra accounts do not
  work in this app;
- speak TLS 1.2. SQL Server 2016 and later do; older ones need their updates;
- be **reachable from the phone**: the same Wi-Fi or a VPN, with the port (1433) open in the firewall. Do not open
  SQL Server to the internet for this.

An address can be `192.168.1.20`, `server,1433` or `server\INSTANCE`. Named instances also need UDP port 1434.

A server that was just installed has a certificate that nobody has signed. The app then shows it and asks. **Trust
it** accepts only this one certificate. Such a server makes a new one at every restart, so the app asks again after
that.

### Try it with a demo database

[workshop.sql](app/src/test/resources/workshop.sql) builds a made-up bicycle workshop with a bit of everything.
It replaces a database called `Workshop` and touches nothing else. With Docker:

```bash
docker run -d --name workshop -p 1433:1433 -e ACCEPT_EULA=Y -e MSSQL_SA_PASSWORD='<a strong password>' mcr.microsoft.com/mssql/server:2025-latest
docker cp app/src/test/resources/workshop.sql workshop:/tmp/workshop.sql
docker exec workshop sh -c 'SQLCMDPASSWORD="$MSSQL_SA_PASSWORD" /opt/mssql-tools18/bin/sqlcmd -C -I -S localhost -U sa -i /tmp/workshop.sql'
```

In the app the address is that of your computer in the Wi-Fi, and the user is `sa`.

## Good to know

- **Passwords** are encrypted with a key that never leaves the phone's keystore. Servers and open queries are kept
  out of backups.
- **Open queries** keep their text when the app is closed. Results and open transactions do not survive that.
- **Long queries** run on while you use other apps, as long as Android keeps this one alive. For work that takes
  many minutes, use a job on the server.
- **Results** are written to the phone's storage, not to its memory, so millions of rows are possible. A run keeps its
  first 100 results and ends at 10 million rows. Sorting and filtering in the app ends at 50,000 rows.
- **Editing rows** needs a table with a key. A change goes to the server when you tap Save, and only the columns
  that you changed are written.
- **Checked so far** with SQL Server 2025, on emulators with Android 8 and 16. Not tried yet: a real phone, Azure
  SQL and older versions of SQL Server.

## Tests

```bash
./gradlew :app:testDebugUnitTest
```

The tests that talk to a server run only when these variables name one that may be written to. They build the
`Workshop` database and a few small ones there, and make and remove a login:

```bash
export SCHEMALINE_SERVER=127.0.0.1,1433 SCHEMALINE_USER=sa SCHEMALINE_PASSWORD='<its password>'
```

`SCHEMALINE_TRUST` can name a Java key store (password `changeit`) with the authority that signed the server's
certificate for `localhost`; then the check of certificates is tested, too. One more test runs only on a server that
tells `Sales` from `sales`, such as a container started with `-e MSSQL_COLLATION=Latin1_General_100_CS_AS`. With
`SCHEMALINE_SHOTS` set to a folder, the tests save pictures of the pages there.

## How it is built

| Folder in `app/src/main/kotlin/app/schemaline` | What it does |
| --- | --- |
| `tds` | The client for SQL Server, written from the public [MS-TDS](https://learn.microsoft.com/en-us/openspecs/windows_protocols/ms-tds/) description: sign-in, TLS, types, results, stopping |
| `sql` | Reads SQL for colours, suggestions, formatting and `GO`; reads execution plans |
| `data` | The catalog, scripts of objects, results on disk, exports, editing rows, notebooks, what the app remembers |
| `ui` | Theme, the SQL editor, the grid, charts, Markdown |
| `screens` | The pages |

Schemaline is not made by Microsoft and has no connection to it. SQL Server is a trademark of Microsoft.

## License

MIT ([LICENSE](LICENSE)). The icons are from [Lucide](https://lucide.dev) and keep their own license, ISC
([lucide-LICENSE.txt](app/src/main/assets/lucide-LICENSE.txt)).
