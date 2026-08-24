# Deploying as a systemd service

The files here install p2 as `/opt/notification` on a server that already runs ejabberd.

| file | destination |
| --- | --- |
| `p2-0.3.2.jar` (built with `mvn package`) | `/opt/notification/p2-0.3.2.jar` |
| `config.example.json`, filled in | `/opt/notification/config.json` |
| `notification.service` | `/etc/systemd/system/notification.service` |

Real credentials never live in this folder. `config.json`, `*.p8` and `*.local.md` are ignored by
git; keep the filled in copies on the server and in a password manager.

## Install

```bash
# folder + user
mkdir -p /opt/notification
useradd -r -s /sbin/nologin -d /opt/notification notification

# upload the jar and config.json into /opt/notification, then
chown -R notification:notification /opt/notification
chmod 640 /opt/notification/config.json

# database (p2 creates its own table on first push)
mysql -e "create database p2 character set utf8mb4;"
mysql -e "create user 'p2'@'localhost' identified by 'CHANGEME';"
mysql -e "grant all privileges on p2.* to 'p2'@'localhost'; flush privileges;"

# service
cp notification.service /etc/systemd/system/
systemctl daemon-reload
systemctl enable --now notification
journalctl -u notification -f
```

To upgrade: upload the new jar over the old one and `systemctl restart notification`. The file name
does not change, so the unit stays as it is.

## ejabberd

p2 connects out to ejabberd as an external component (XEP-0114), so it needs a host entry on an
`ejabberd_service` listener. An existing listener can carry more than one component:

```yaml
  -
    port: 5180
    ip: "127.0.0.1"
    module: ejabberd_service
    check_from: false
    shaper: none
    hosts:
      "notification.example.tld":
        password: "MATCH-THE-SHARED-SECRET-IN-CONFIG-JSON"
```

`mod_push` (and ideally `mod_push_keepalive`) must be enabled for the virtual host. The component is
internal to ejabberd: as long as the accounts live on the same server it needs **no DNS record and
no reverse proxy** - nothing ever reaches it over HTTP. Accounts on foreign servers would need DNS
plus s2s for the component host.

Apply with `ejabberdctl reload_config`.

## APNS

Upload the `.p8` next to the jar and lock it down - it is a credential that can push to any app in
the Apple team:

```bash
chown notification:notification /opt/notification/AuthKey_XXXXXXXXXX.p8
chmod 600 /opt/notification/AuthKey_XXXXXXXXXX.p8
```

`modules` maps every `pushModule` name the iOS app can send to a bundle id. Pointing all of the
names at the same bundle id means no build variant can miss. `bundleId` and `sandbox` outside
`modules` are only used by clients that register with `register-push-apns`; for a Monal style client
the environment comes from the `-sandbox` suffix instead. Full explanation in
[../docs/ios-push.md](../docs/ios-push.md).

## Reading the log

A healthy start:

```
APNS configured with token based authentication (team=..., key=...)
APNS push modules: {...}
configured push services: [APNS]
```

and then silence - which means the component authenticated against ejabberd. `Failed to connect to
127.0.0.1:5180` means the shared secret or the host entry does not match.

A push:

```
attempt alert push to APNS your.bundle.id (production)
push to APNS was successful
```

Anything else names its own cause; the table at the end of [../docs/ios-push.md](../docs/ios-push.md)
maps each message to what to fix.
