# iOS push (APNS)

p2 serves two kinds of clients, and it tells them apart by what arrives with the push:

| client | how it registers | what p2 receives |
| --- | --- | --- |
| Conversations style (Android) | ad-hoc command `register-push-apns` / `register-push-fcm` | node + `secret` publish option; the token is looked up in the database |
| Monal style (iOS, Quicksy/Monal forks) | nothing - it enables push directly on its own server | node **is** the APNS device token, plus a `pushModule` publish option |

Both work at the same time. The Android side is unaffected by anything in this document.

## Apple credentials

Configure **one** authentication method in the `apns` block; configuring both is refused at startup.

Token based (recommended - one key covers every app of the team and both environments, and it
never expires):

```json
"apns": {
    "key": "/opt/notification/AuthKey_ABCDE12345.p8",
    "keyId": "ABCDE12345",
    "teamId": "1A2B3C4D5E",
    "modules": {
        "quicksyProdiOS": "im.quicksy.app",
        "quicksyProdCatalyst": "im.quicksy.app"
    },
    "alertPush": true
}
```

Certificate based (legacy): `"certificate"` and `"privateKey"`, both PEM encoded, the key in PKCS#8
(`openssl pkcs8 -topk8 -nocrypt`). APNS certificates expire yearly and are bound to a single app, so
they cannot serve more than one push module.

## Push modules

A Monal client never registers with the app server. It names the app it belongs to with a
`pushModule` publish option, built in `XMPPIQ.m`:

```objc
#elif defined(IS_QUICKSY)
    [pushModule appendString:@"quicksyProdiOS"];
#else
    [pushModule appendString:@"monalProdiOS"];
#endif
    if([[HelperTools defaultsDB] boolForKey:@"isSandboxAPNS"])
        [pushModule appendString:@"-sandbox"];
```

`modules` maps that name to the bundle id p2 sends to Apple as the `apns-topic`. The name has to
match what the app sends character for character - a mismatch means the push is answered with
`item-not-found`, and the user's server then disables push for that device.

The `-sandbox` suffix the client appends is handled automatically: `quicksyProdiOS-sandbox` resolves
to the bundle id configured for `quicksyProdiOS` and switches to `api.sandbox.push.apple.com`. One
entry therefore covers a debug build from Xcode and a production build at the same time. Add an
explicit `"quicksyProdiOS-sandbox"` entry only if the sandbox build uses a different bundle id.

Which names your build sends depends on how it was compiled:

| build | module name |
| --- | --- |
| Quicksy iOS, release | `quicksyProdiOS` |
| Quicksy iOS, Xcode debug | `quicksyProdiOS-sandbox` |
| Quicksy Mac Catalyst | `quicksyProdCatalyst` |
| alpha builds | `monalAlpha` |

`bundleId` (outside `modules`) is only used for clients that registered with `register-push-apns`;
it can be left out entirely when no such client exists.

`alertPush` defaults to true: every push is sent as an alert with `mutable-content`, which is what
wakes Monal's Notification Service Extension so it can fetch and decrypt the real message. Set it to
false only if the app explicitly wants silent pushes - iOS throttles those heavily.

## What the client sends

Monal style, no registration, node is the device token:

```xml
<iq type="set" id="x1">
  <enable xmlns="urn:xmpp:push:0" jid="notification.example.tld" node="APNS-DEVICE-TOKEN">
    <x xmlns="jabber:x:data" type="submit">
      <field var="FORM_TYPE"><value>http://jabber.org/protocol/pubsub#publish-options</value></field>
      <field var="pushModule"><value>quicksyProdiOS</value></field>
    </x>
  </enable>
</iq>
```

Because there is no shared secret in this flow, p2 only accepts such a push from a server - a JID
without a local part, which is what ejabberd uses when it publishes. A push claiming to come from an
individual account is answered with `forbidden`.

Conversations style, for reference:

```xml
<iq to="notification.example.tld" type="set" id="x1">
  <command xmlns="http://jabber.org/protocol/commands" action="execute" node="register-push-apns">
    <x xmlns="jabber:x:data" type="submit">
      <field var="token"><value>APNS-DEVICE-TOKEN</value></field>
      <field var="device-id"><value>STABLE-DEVICE-ID</value></field>
    </x>
  </command>
</iq>
```

p2 answers with `jid`, `node` and `secret`, which the client passes to its own server in the
`<enable/>` above, using `secret` instead of `pushModule`.

## Payload

No message content ever leaves p2 - the push carries a fixed placeholder plus, for registered
clients, the salted account and channel hashes:

```json
{"aps":{"alert":{"title":"New Message","body":"You have a new message."},"sound":"default","mutable-content":1},"account":"..."}
```

The app replaces title and body from its extension once it has fetched the real message.

## Troubleshooting

| log line | meaning |
| --- | --- |
| `no bundle id configured for pushModule=X; configured modules are [...]` | the name in `modules` does not match what the app sends |
| `ignoring direct push from user@domain` | the push did not come from a server JID |
| `push to APNS failed with response code=403, body={"reason":"InvalidProviderToken"}` | wrong key, keyId or teamId |
| `code=400 ... DeviceTokenNotForTopic` | the bundle id in `modules` is not the app the token belongs to |
| `APNS rejected the device token` (410) | the app was uninstalled; the server disables push for it |
| `code=400 ... BadDeviceToken` | production endpoint with a sandbox token or the other way round - check the `-sandbox` suffix |
