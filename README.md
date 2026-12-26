# REAL SMP - SignShop

Initial project scaffold for Paper 1.21.11 / Java 21+ with MariaDB persistence.

## Build locally

Requires JDK 21+ and Gradle. From the project root:

```powershell
gradle build
```

The shaded plugin jar will be at `build/libs/SignShop-0.1.0-SNAPSHOT.jar`.

## Build on GitHub Actions

Push this project to a GitHub repository. The workflow at `.github/workflows/build.yml` builds the plugin on every push and pull request. Open the repository's **Actions** tab, open the latest successful run, and download the `SignShop-jar` artifact.

## Cooldown behavior

Cooldown is disabled by default (`enabled: false`, `seconds: 0`). Only players with `signshop.admin` can change it with `/sign shop admin cooldown <seconds>`. Use `0` to disable it. The purchase listener will consume this setting when purchase processing is implemented.

## Install

1. Build the project.
2. Copy the jar into the SMP server's `plugins` folder.
3. Start once to generate `plugins/SignShop/config.yml`.
4. Set the MariaDB password in that config (do not share it in chat).
5. Restart the server.

## Current stage

This is the foundation, not a finished production plugin yet. It creates separate MariaDB tables for shops, roles and permanent transaction history; defines the configuration and permission model; and establishes the plugin entry points. Shop registration, Vault/Diamond Economy purchase transactions, full shop-role persistence, sign rendering, statistics commands and robust atomic inventory handling are the next implementation stage.
