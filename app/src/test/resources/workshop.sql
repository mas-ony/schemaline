-- A bicycle workshop, made up for trying Schemaline: a bit of everything that a database can have.
USE master;
GO
IF DB_ID(N'Workshop') IS NOT NULL
BEGIN
    ALTER DATABASE Workshop SET SINGLE_USER WITH ROLLBACK IMMEDIATE;
    DROP DATABASE Workshop;
END
GO
CREATE DATABASE Workshop;
GO
ALTER DATABASE Workshop SET QUERY_STORE = ON (QUERY_CAPTURE_MODE = ALL);
GO
USE Workshop;
GO
CREATE SCHEMA shop;
GO
CREATE SCHEMA stock;
GO
CREATE TYPE shop.Phone FROM varchar(24) NOT NULL;
GO
CREATE TYPE stock.PartList AS TABLE (part_id int NOT NULL PRIMARY KEY, amount int NOT NULL CHECK (amount > 0));
GO
CREATE SEQUENCE shop.TicketNumber AS int START WITH 5000 INCREMENT BY 5;
GO
CREATE TABLE shop.Customers (
    customer_id int IDENTITY(1, 1) NOT NULL,
    name nvarchar(80) NOT NULL,
    email varchar(120) NULL,
    phone shop.Phone,
    city nvarchar(60) NOT NULL CONSTRAINT DF_Customers_city DEFAULT (N'Bandung'),
    since date NOT NULL CONSTRAINT DF_Customers_since DEFAULT (CONVERT(date, SYSDATETIME())),
    newsletter bit NOT NULL CONSTRAINT DF_Customers_newsletter DEFAULT ((0)),
    notes nvarchar(max) NULL,
    CONSTRAINT PK_Customers PRIMARY KEY CLUSTERED (customer_id),
    CONSTRAINT UQ_Customers_email UNIQUE (email),
    CONSTRAINT CK_Customers_name CHECK (LEN(name) > 1)
);
CREATE TABLE shop.Bikes (
    bike_id int IDENTITY(100, 1) NOT NULL CONSTRAINT PK_Bikes PRIMARY KEY,
    customer_id int NOT NULL CONSTRAINT FK_Bikes_Customers REFERENCES shop.Customers (customer_id) ON DELETE CASCADE,
    maker nvarchar(40) NOT NULL,
    model nvarchar(60) NULL,
    kind varchar(12) NOT NULL CONSTRAINT CK_Bikes_kind CHECK (kind IN ('city', 'road', 'mountain', 'folding', 'electric')),
    frame_cm decimal(4, 1) NULL,
    built smallint NULL
);
CREATE TABLE shop.Repairs (
    repair_id int IDENTITY(1, 1) NOT NULL CONSTRAINT PK_Repairs PRIMARY KEY,
    ticket int NOT NULL CONSTRAINT DF_Repairs_ticket DEFAULT (NEXT VALUE FOR shop.TicketNumber),
    bike_id int NOT NULL CONSTRAINT FK_Repairs_Bikes REFERENCES shop.Bikes (bike_id) ON DELETE CASCADE,
    opened_at datetime2(0) NOT NULL CONSTRAINT DF_Repairs_opened DEFAULT (SYSDATETIME()),
    closed_at datetime2(0) NULL,
    labour money NOT NULL CONSTRAINT DF_Repairs_labour DEFAULT ((0)),
    parts money NOT NULL CONSTRAINT DF_Repairs_parts DEFAULT ((0)),
    total AS (labour + parts) PERSISTED,
    is_open AS (CONVERT(bit, CASE WHEN closed_at IS NULL THEN 1 ELSE 0 END)),
    work_order xml NULL,
    changed rowversion NOT NULL
);
CREATE TABLE stock.Parts (
    part_id int NOT NULL CONSTRAINT PK_Parts PRIMARY KEY,
    code uniqueidentifier NOT NULL CONSTRAINT DF_Parts_code DEFAULT (NEWID()),
    name nvarchar(80) NOT NULL,
    price decimal(10, 2) NOT NULL,
    in_stock int NOT NULL,
    reorder_at int NOT NULL,
    picture varbinary(max) NULL,
    details nvarchar(max) NULL CONSTRAINT CK_Parts_details CHECK (ISJSON(details) = 1)
);
CREATE TABLE stock.RepairParts (
    repair_id int NOT NULL,
    part_id int NOT NULL,
    amount int NOT NULL,
    price decimal(10, 2) NOT NULL,
    CONSTRAINT PK_RepairParts PRIMARY KEY (repair_id, part_id),
    CONSTRAINT FK_RepairParts_Repairs FOREIGN KEY (repair_id) REFERENCES shop.Repairs (repair_id) ON DELETE CASCADE ON UPDATE NO ACTION,
    CONSTRAINT FK_RepairParts_Parts FOREIGN KEY (part_id) REFERENCES stock.Parts (part_id)
);
-- Names that need brackets, and a table without a key.
CREATE TABLE dbo.[odd ]] name] ([order] int NULL, [with space] nvarchar(20) NULL, [ünï] datetimeoffset(3) NULL);
GO
CREATE NONCLUSTERED INDEX IX_Repairs_bike ON shop.Repairs (bike_id, opened_at DESC) INCLUDE (labour, parts);
CREATE UNIQUE INDEX UX_Repairs_ticket ON shop.Repairs (ticket) WHERE ticket > 0;
CREATE STATISTICS ST_Bikes_maker ON shop.Bikes (maker, kind);
GO
CREATE VIEW shop.OpenRepairs WITH SCHEMABINDING
AS
SELECT r.repair_id, r.ticket, c.name AS customer, b.maker, b.model, r.opened_at
FROM shop.Repairs AS r
JOIN shop.Bikes AS b ON b.bike_id = r.bike_id
JOIN shop.Customers AS c ON c.customer_id = b.customer_id
WHERE r.closed_at IS NULL;
GO
CREATE FUNCTION shop.Vat (@amount money, @rate decimal(4, 2) = 11.00) RETURNS money
AS
BEGIN
    RETURN ROUND(@amount * @rate / 100, 2);
END;
GO
CREATE FUNCTION shop.RepairsOf (@customer_id int) RETURNS TABLE
AS
RETURN SELECT r.repair_id, r.ticket, r.total FROM shop.Repairs AS r JOIN shop.Bikes AS b ON b.bike_id = r.bike_id WHERE b.customer_id = @customer_id;
GO
-- Closes a repair and gives back what it costs.
CREATE PROCEDURE shop.CloseRepair
    @ticket int,
    @labour money = 0,
    @total money OUTPUT
AS
BEGIN
    SET NOCOUNT ON;
    UPDATE shop.Repairs SET closed_at = SYSDATETIME(), labour = @labour WHERE ticket = @ticket AND closed_at IS NULL;
    IF @@ROWCOUNT = 0 THROW 50001, N'There is no open repair with this ticket.', 1;
    SELECT @total = total FROM shop.Repairs WHERE ticket = @ticket;
END;
GO
CREATE TRIGGER shop.KeepParts ON shop.Repairs AFTER DELETE
AS
SET NOCOUNT ON;
UPDATE p SET in_stock += rp.amount FROM stock.Parts AS p JOIN stock.RepairParts AS rp ON rp.part_id = p.part_id JOIN deleted AS d ON d.repair_id = rp.repair_id;
GO
CREATE TRIGGER NoTableDrops ON DATABASE FOR DROP_TABLE
AS
IF ORIGINAL_LOGIN() = N'guest' ROLLBACK;
GO
CREATE SYNONYM dbo.Tickets FOR shop.Repairs;
CREATE USER mechanic WITHOUT LOGIN WITH DEFAULT_SCHEMA = shop;
CREATE ROLE counter;
ALTER ROLE counter ADD MEMBER mechanic;
GRANT SELECT, INSERT ON SCHEMA::shop TO counter;
GO
DECLARE @names nvarchar(max) = N'Ayu Lestari,Bagus Pratama,Citra Dewi,Dimas Saputra,Eka Wulandari,Farid Hidayat,Gita Maharani,Hendra Gunawan,Indah Permata,Joko Susilo,Kirana Putri,Lukman Hakim,Maya Anggraini,Nanda Kusuma,Oscar Wijaya,Putri Rahayu,Raka Mahendra,Sari Utami,Taufik Ramadhan,Vina Marlina';
INSERT INTO shop.Customers (name, email, phone, city, since, newsletter, notes)
SELECT value, LOWER(REPLACE(value, N' ', N'.')) + '@example.com', '+62 800 ' + RIGHT('000' + CONVERT(varchar(4), ordinal), 4),
    CHOOSE(ordinal % 4 + 1, N'Bandung', N'Surabaya', N'Yogyakarta', N'Denpasar'), DATEADD(day, -97 * ordinal, '2026-12-01'), ordinal % 3 % 2, IIF(ordinal % 7 = 0, N'Prefers a call.' + NCHAR(10) + N'Not before 10 o''clock.', NULL)
FROM STRING_SPLIT(@names, N',', 1);
INSERT INTO shop.Bikes (customer_id, maker, model, kind, frame_cm, built)
SELECT c.customer_id, CHOOSE(n.value % 5 + 1, N'Rana', N'Kelok', N'Velta', N'Sadewa', N'Morro'), N'Model ' + CONVERT(nvarchar(4), n.value * 7),
    CHOOSE(n.value % 5 + 1, 'city', 'road', 'mountain', 'folding', 'electric'), 46 + n.value % 14 + 0.5, 2010 + n.value % 16
FROM GENERATE_SERIES(1, 32) AS n JOIN shop.Customers AS c ON c.customer_id = n.value % 20 + 1;
INSERT INTO stock.Parts (part_id, name, price, in_stock, reorder_at, picture, details)
SELECT value, CHOOSE(value, N'Chain', N'Brake pads', N'Inner tube', N'Tyre 28"', N'Saddle', N'Pedals', N'Bell', N'Front light', N'Rear light', N'Gear cable', N'Battery 48 V', N'Handlebar tape'),
    CHOOSE(value, 145000, 60000, 45000, 185000, 220000, 175000, 25000, 95000, 80000, 35000, 4750000, 70000), 5 + value * 13 % 37, 10, IIF(value = 1, 0x89504E470D0A1A0A, NULL),
    N'{"supplier":"' + CHOOSE(value % 3 + 1, N'Roda Jaya', N'Sinar Gir', N'Pedalindo') + N'","weight_g":' + CONVERT(nvarchar(6), value * 85) + N',"tags":["spare","' + CHOOSE(value % 2 + 1, N'small', N'large') + N'"]}'
FROM GENERATE_SERIES(1, 12);
INSERT INTO shop.Repairs (bike_id, opened_at, closed_at, labour, work_order)
SELECT 100 + value * 7 % 32, DATEADD(hour, value * 53, '2025-01-06 08:30'), IIF(value > 310, NULL, DATEADD(hour, value * 53 + 20 + value % 60, '2025-01-06 08:30')), 50000 + value % 9 * 25000,
    IIF(value % 10 = 0, N'<order><step minutes="' + CONVERT(nvarchar(4), value % 45 + 5) + N'">Clean the drivetrain</step><step minutes="15">Test ride</step></order>', NULL)
FROM GENERATE_SERIES(1, 320);
INSERT INTO stock.RepairParts (repair_id, part_id, amount, price)
SELECT r.repair_id, p.part_id, r.repair_id % 2 + 1, p.price FROM shop.Repairs AS r JOIN stock.Parts AS p ON p.part_id = r.repair_id % 12 + 1 OR p.part_id = r.repair_id % 5 + 1;
UPDATE r SET parts = x.cost FROM shop.Repairs AS r CROSS APPLY (SELECT SUM(amount * price) AS cost FROM stock.RepairParts AS rp WHERE rp.repair_id = r.repair_id) AS x WHERE x.cost IS NOT NULL;
INSERT INTO dbo.[odd ]] name] VALUES (1, N'one', '2026-12-23 09:00 +07:00'), (1, N'one', '2026-12-23 09:00 +07:00'), (NULL, NULL, NULL);
GO
