# REAL SMP SignShop

Independent Paper 1.21.11 plugin. It does not depend on Diamond Economy; it hooks the active Vault Economy provider at runtime. When Diamond Economy is installed and registered as the Vault provider, SignShop uses its virtual balances automatically.

## Commands
- `/sign_shop` - help
- `/sign_shop create` - look at a sign attached to a chest/barrel while holding the product
- `/sign_shop item`, `amount <n>`, `price <n>`, `info`
- `addmember <player>`, `removemember <player>`
- `addcoowner <player>`, `removecoowner <player>`
- `transfer <player>`, `delete`
- `/sign_shop admin`, `admin cooldown <seconds>`, `admin price <min> <max>`
- `admin stats <player>`, `admin history <player>`, `admin delete <shopId>`

## Permissions
- `signshop.admin` is an explicit permission (not granted to OP automatically).
- `signshop.limit.3`, `.5`, `.10`, or `signshop.limit.unlimited` controls shop limits. Highest numeric permission wins.
- Default shop limit is 3.

## Economy
Vault must be installed and provide an Economy service. Diamond Economy can be installed independently later and register as Vault provider. Buyer is charged virtual balance; physical Diamonds are inserted into the shop container as seller proceeds.

## Build
GitHub Actions builds a shaded JAR with the MariaDB JDBC driver. Download the `SignShop-jar` artifact from the Actions run for this branch.

## Important beta notes
This branch is an initial functional beta, not yet production-certified. Test on a backup server first. Transaction log failure refunds the Vault withdrawal, but cross-plugin database operations cannot provide a true distributed transaction. This beta currently supports chest/barrel containers and a directly adjacent sign. Review purchase and protection behavior before public deployment.
