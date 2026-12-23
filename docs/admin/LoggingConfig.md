# Wikantik Logging Configuration Guide

This guide is for operators who need to change where Wikantik writes logs, how they rotate, or what level each component logs at. It covers the Log4j2 setup, the `wikantik.use.external.logconfig` switch, and the log file locations without Docker, in a development checkout and in the container.

## Understanding `wikantik.use.external.logconfig`

### The Logging Stack

Wikantik routes all logging through Log4j2:

```
Application Code → SLF4J API → log4j-slf4j2-impl → Log4j2 Core
```

The relevant JARs ship in `WEB-INF/lib/` of the deployed WAR; exact
versions are pinned in the root `pom.xml`'s `<dependencyManagement>`:

- `slf4j-api` — Facade API
- `log4j-slf4j2-impl` — Routes SLF4J 2.x to Log4j2
- `log4j-api`, `log4j-core` — Log4j2 API + implementation

### Log4j2 configuration file locations

| Environment | Config file path |
|-------------|-----------------|
| Without Docker | `log4j2.xml` in the settings folder you pass to `bin/wikantik-run.sh` |
| Development checkout | `run/conf/log4j2.xml` |
| Container | `/opt/wikantik/conf/log4j2.xml` (copied from `docker/config/log4j2-docker.xml` by the `Dockerfile`) |

The settings folder comes first on the class path, so Log4j2 finds its
`log4j2.xml`.

In a checkout, `bin/deploy-local.sh` creates `run/conf/log4j2.xml` from
`wikantik-war/src/main/config/local/log4j2.xml.template` when it is missing. The
same template serves an install without Docker. It writes to
`${sys:server.tomcat.basedir}/logs`, the `logs/` folder beside the settings folder.

In the container, `docker/entrypoint.sh` writes
`wikantik.use.external.logconfig = true` into the generated
`wikantik-custom.properties`, so the baked file is the active configuration. It
writes `wikantik.log` and `security.log` to `/var/wikantik/logs` and sends
ECS-format JSON to the console (`docker logs`). The server's own messages are part
of that stream. To override the file, volume-mount your own over
`/opt/wikantik/conf/log4j2.xml`.

### The HTTP access log

The server writes one line per request to `logs/access.<date>.log` under the folder
that holds the settings folder: `/opt/wikantik/logs/` in the container, `run/logs/`
in a checkout. Files are kept 14 days. It is not configured in `log4j2.xml`. Lines
hold client addresses.

### How `wikantik.use.external.logconfig` works

**When `false` (default):** the `appender.*`, `logger.*` and `rootLogger.*`
entries declared in `ini/wikantik.properties` (a console appender plus a rolling
file under `${sys:java.io.tmpdir}/wikantik.log`) replace whatever `log4j2.xml`
configured. A `log4j2.xml` in the settings folder is therefore overridden until
you set the property to `true`.
1. Wikantik reads all properties from `wikantik.properties` / `wikantik-custom.properties`
2. It filters properties starting with: `appender`, `logger`, `rootLogger`, `filter`,
   `status`, `dest`, `name`, `properties`, `property`, or `log4j2`
3. These are fed into Log4j2's `PropertiesConfigurationFactory`
4. Log4j2 is reconfigured programmatically

**When `true`:**
1. Wikantik does nothing with logging configuration
2. Log4j2 uses its standard automatic configuration mechanism
3. It searches the classpath for: `log4j2-test.xml`, `log4j2.xml`, `log4j2.properties`
4. Or you can specify `-Dlog4j2.configurationFile=/path/to/config.xml`

Because the settings folder is first on the class path, Log4j2 picks up its
`log4j2.xml` automatically when `wikantik.use.external.logconfig = true`.

---

## External XML Configuration Setup

Use a separate `log4j2.xml` file with full Log4j2 capabilities.

### Step 1: Set in wikantik-custom.properties

```properties
wikantik.use.external.logconfig = true
```

Also remove any existing broken logging lines (`log4j.*` properties are Log4j 1.x
syntax and will be ignored).

### Step 2: Edit the file

Edit the file for your environment (see the table above). `bin/redeploy.sh` and
`bin/deploy-local.sh` do not overwrite an existing `run/conf/log4j2.xml`. To start
from the template again:

```bash
cp wikantik-war/src/main/config/local/log4j2.xml.template run/conf/log4j2.xml
```

The template writes `wikantik.log`, `security.log` and `access.log` (page views,
logger `com.wikantik.WikiServlet`).

### Example XML configuration

```xml
<?xml version="1.0" encoding="UTF-8"?>
<Configuration status="WARN" name="Wikantik-Production" monitorInterval="30">
    <Properties>
        <!-- The logs/ folder beside the settings folder -->
        <Property name="logDir">${sys:server.tomcat.basedir}/logs</Property>
        <Property name="pattern">%d{yyyy-MM-dd HH:mm:ss.SSS} [%t] %-5level %logger{36} - %msg%n</Property>
    </Properties>

    <Appenders>
        <!-- Console output -->
        <Console name="Console" target="SYSTEM_OUT">
            <PatternLayout pattern="%highlight{[%-5level]} %d{HH:mm:ss.SSS} [%t] %c{1.} - %msg%n"/>
        </Console>

        <!-- Main application log with daily rotation -->
        <RollingFile name="AppLog"
                     fileName="${logDir}/wikantik.log"
                     filePattern="${logDir}/wikantik-%d{yyyy-MM-dd}-%i.log.gz">
            <PatternLayout pattern="${pattern}"/>
            <Policies>
                <TimeBasedTriggeringPolicy interval="1"/>
                <SizeBasedTriggeringPolicy size="50MB"/>
            </Policies>
            <DefaultRolloverStrategy max="30"/>
        </RollingFile>

        <!-- Security audit log -->
        <RollingFile name="SecurityLog"
                     fileName="${logDir}/security.log"
                     filePattern="${logDir}/security-%d{yyyy-MM-dd}.log.gz">
            <PatternLayout pattern="%d{ISO8601} %level %msg%n"/>
            <Policies>
                <TimeBasedTriggeringPolicy interval="1"/>
            </Policies>
            <DefaultRolloverStrategy max="90"/>
        </RollingFile>
    </Appenders>

    <Loggers>
        <!-- Wikantik core -->
        <Logger name="com.wikantik" level="INFO" additivity="false">
            <AppenderRef ref="Console"/>
            <AppenderRef ref="AppLog"/>
        </Logger>

        <!-- Security events (login, logout, access denied) -->
        <Logger name="SecurityLog" level="INFO" additivity="false">
            <AppenderRef ref="SecurityLog"/>
        </Logger>

        <!-- Database connection issues -->
        <Logger name="org.apache.tomcat.dbcp" level="WARN"/>

        <!-- Lucene search indexing -->
        <Logger name="com.wikantik.search" level="INFO"/>

        <!-- Root: catch-all -->
        <Root level="WARN">
            <AppenderRef ref="Console"/>
        </Root>
    </Loggers>
</Configuration>
```

### Step 3: Restart

```bash
bin/local-app.sh restart                      # checkout
sudo systemctl restart wikantik               # systemd service
bin/container.sh -e prod restart wikantik     # container
```

A running wiki also re-reads the file when it has `monitorInterval`.

### Step 4: Verify

```bash
tail -f run/logs/wikantik.out    # checkout console output
ls -la run/logs/
```

---

## Path reference by environment

| Environment | Log directory | Console output | Config file |
|-------------|---------------|----------------|-------------|
| Checkout | `run/logs/` | `run/logs/wikantik.out` (previous run: `wikantik.out.old`) | `run/conf/log4j2.xml` |
| Without Docker, systemd | `logs/` beside the settings folder | `journalctl -u wikantik` | `<settings folder>/log4j2.xml` |
| Container | `/var/wikantik/logs/` | `docker logs` | `/opt/wikantik/conf/log4j2.xml` |

The template uses `${sys:server.tomcat.basedir}`, which `bin/wikantik-run.sh` sets
to the folder that holds the settings folder. The container file hard-codes
`/var/wikantik/logs`.

---

## Customizing the log directory

The `logDir` property is referenced throughout the config as `${logDir}`, so changing
it in one place updates all appenders:

```xml
<Properties>
    <!-- Options: -->
    <!-- Portable (recommended): -->
    <Property name="logDir">${sys:server.tomcat.basedir}/logs</Property>
    <!-- Standard Linux system log location: -->
    <!-- <Property name="logDir">/var/log/wikantik</Property> -->
    <!-- Environment variable with fallback: -->
    <!-- <Property name="logDir">${env:WIKANTIK_LOG_DIR:-/var/log/wikantik}</Property> -->
</Properties>
```

### System property lookups

| Lookup | Description | Example (bare-metal local) |
|--------|-------------|---------------------------|
| `${sys:server.tomcat.basedir}` | Folder that holds the settings folder | `<repo>/run` |
| `${sys:java.io.tmpdir}` | Java temp directory | `/tmp` |
| `${sys:user.home}` | User home directory | `/home/alice` |

**Important:** the user that runs the wiki needs write permission on the chosen log
directory. `bin/deploy-local.sh` creates `run/logs/`.

---

## Log4j2 Configuration Reference

### Log Levels (in order of severity)

| Level | Description |
|-------|-------------|
| TRACE | Finest-grained debug information |
| DEBUG | Detailed debug information |
| INFO  | General operational messages |
| WARN  | Warning conditions |
| ERROR | Error conditions |
| FATAL | Critical errors causing shutdown |

### Common Pattern Layout Tokens

| Token | Description |
|-------|-------------|
| `%d{pattern}` | Date/time with specified format |
| `%t` | Thread name |
| `%p` or `%level` | Log level |
| `%c{n}` | Logger name (n = precision) |
| `%C{n}` | Class name |
| `%M` | Method name |
| `%L` | Line number |
| `%m` or `%msg` | Log message |
| `%n` | Newline |
| `%X{key}` | Thread context map (MDC) value — used by RequestCorrelationFilter for `trace.id`, `transaction.id` and the other ECS request keys |
| `%highlight{pattern}` | ANSI color highlighting |

### Useful Wikantik Logger Names

| Logger | Purpose |
|--------|---------|
| `com.wikantik` | All Wikantik classes |
| `com.wikantik.ui.WikiServletFilter` | Page request handling |
| `com.wikantik.auth` | Authentication/authorization |
| `com.wikantik.search` | Lucene search indexing |
| `com.wikantik.providers` | Page/attachment providers |
| `SecurityLog` | Security audit events |
| `SpamLog` | Spam filter events |

---

## Advanced Features

### Hot Reload Configuration

Add `monitorInterval` to automatically reload config changes (value in seconds):

```xml
<Configuration status="WARN" monitorInterval="30">
```

### Async Logging (Performance)

Wrap appenders for non-blocking logging:

```xml
<Appenders>
    <RollingFile name="AppLogFile" .../>
    <Async name="AppLog">
        <AppenderRef ref="AppLogFile"/>
    </Async>
</Appenders>
```

### Syslog Appender (Centralized Logging)

```xml
<Syslog name="Syslog"
        host="logserver.example.com"
        port="514"
        protocol="UDP"
        facility="LOCAL0"
        appName="wikantik"/>
```

### Filter Sensitive Data

```xml
<RollingFile name="AppLog" ...>
    <RegexFilter regex=".*password.*" onMatch="DENY" onMismatch="ACCEPT"/>
    <PatternLayout .../>
</RollingFile>
```

---

## Sources

- The `log4j2.xml` template used by `bin/deploy-local.sh`:
  `wikantik-war/src/main/config/local/log4j2.xml.template`
- The container baked config:
  `docker/config/log4j2-docker.xml`
- The canonical `wikantik.properties` defaults:
  `wikantik-main/src/main/resources/ini/wikantik.properties`
- [Log4j2 Configuration Manual](https://logging.apache.org/log4j/2.x/manual/configuration.html)
