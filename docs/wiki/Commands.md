# AquariusProxy Commands Documentation

## Command Prefixes

#### Discord

`.` (e.g. `.help`)

#### In-game

`/` OR `!` (e.g. `/help`)

#### Terminal

N/A (e.g. `help`)

## Core Commands

### connect

Connects AquariusProxy to the destination MC server

**Aliases:** `c`

**Usage**

  ```connect```


### disconnect

Disconnects AquariusProxy from the destination MC server

**Aliases:** `dc`

**Usage**

  ```disconnect```


### help

AquariusProxy command list

**Aliases:** `h`

**Usage**

  ```help```

  ```help <category>```

  ```help <command>```


### spectator

Configures the Spectator feature.



The spectator whitelist only allows players to join as spectators.

Players who are regular whitelisted (i.e. with the `whitelist` command) can always join as spectators regardless.



Spectator entities control what entity is used to represent spectators in-game.



Full commands allow spectators access to all standard AquariusProxy commands like `connect`, `disconnect`, etc.

If this is disabled, spectators only have access to a limited set of core commands.

**Usage**

  ```spectator on/off```

  ```spectator whitelist add/del <player>```

  ```spectator whitelist addAll <player 1>,<player 2>...```

  ```spectator whitelist list```

  ```spectator whitelist clear```

  ```spectator entity list```

  ```spectator entity <entity>```

  ```spectator publicChat on/off```

  ```spectator chatSendsPrivateMessage on/off```

  ```spectator playerCamOnJoin on/off```

  ```spectator fullCommands on/off```

  ```spectator fullCommands slashCommands on/off```

  ```spectator fullCommands requireRegularWhitelist on/off```

  ```spectator fullCommands serverCommands on/off```

  ```spectator fullCommands prioritizeServerCommands on/off```


### status

Prints the current status of AquariusProxy, the in-game player, and modules.

**Aliases:** `s`

**Usage**

  ```status```

  ```status modules```


### update

Restarts and updates AquariusProxy if `autoUpdate` is enabled

**Aliases:** `restart` / `reboot`

**Usage**

  ```update```


### whitelist

Manages the list of players allowed to login.



Whitelisted players are allowed to both control the account in-game and spectate.



`autoAddAquariusAccount` will add the MC account you have logged in Aquarius with to the whitelist.



Blacklist is only used and shown if the whitelist or spectator whitelist is disabled (see the `unsupported` command`)

**Aliases:** `wl`

**Usage**

  ```whitelist add/del <player>```

  ```whitelist addAll <player 1>,<player 2>...```

  ```whitelist list```

  ```whitelist clear```

  ```whitelist autoAddAquariusAccount on/off```

  ```whitelist blacklist add/del <player>```

  ```whitelist blacklist clear```



## Manage Commands

### auth

Configures the proxy's authentication settings.



To switch accounts, use the `clear` command.



`attempts` configures the number of login attempts before wiping the cache.



`alwaysRefreshOnLogin` will always refresh the token on login instead of trusting the cache. This can cause

Microsoft to rate limit your account. Auth tokens will always refresh in the background even if this is off.



`deviceCode` is the default and recommended authentication type.

If authentication fails, try logging into the account on the vanilla MC launcher and joining a server. Then try again in Aquarius.

If this still fails, try one of the alternate auth types.

**Usage**

  ```auth clear```

  ```auth refreshNow```

  ```auth attempts <int>```

  ```auth alwaysRefreshOnLogin on/off```

  ```auth type <deviceCode/emailAndPassword/prism>```

  ```auth email <email>```

  ```auth password <password>```

  ```auth mention on/off```

  ```auth openBrowser on/off```

  ```auth maxRefreshIntervalMins <minutes>```

  ```auth useClientConnectionProxy on/off```

  ```auth chatSigning on/off```

  ```auth chatSigning force on/off```

  ```auth chatSigning commands on/off```


### autoUpdate

Configures the AutoUpdater.



Updates are not immediately applied while the client is connected.

When an update is found, it will be applied 30 seconds after the next disconnect, or immediately if already disconnected.

**Usage**

  ```autoUpdate on/off```

  ```autoUpdate launcher on/off```


### chatRelay

Configures the Discord ChatRelay feature.



The ChatRelay is a live feed of chat messages and/or connection messages from the server to a Discord channel.



Mentions can be configured when a whisper is received or your name is seen in chat.



Messages typed in the ChatRelay discord channel will be sent as chat messages in-game

Discord message replies will be sent as whispers in-game.



Ignore regex will filter out messages, see here for help writing regex: https://regex101.com/ (Java flavor)

**Usage**

  ```chatRelay on/off```

  ```chatRelay channel <channelId>```

  ```chatRelay connectionMessages on/off```

  ```chatRelay whispers on/off```

  ```chatRelay publicChat on/off```

  ```chatRelay deathMessages on/off```

  ```chatRelay serverMessages on/off```

  ```chatRelay whisperMentions on/off```

  ```chatRelay nameMentions on/off```

  ```chatRelay mentionsWhileConnected on/off```

  ```chatRelay ignoreQueue on/off```

  ```chatRelay sendMessages on/off```

  ```chatRelay ignoreRegex add <regex>```

  ```chatRelay ignoreRegex del <index>```

  ```chatRelay ignoreRegex list```

  ```chatRelay ignoreRegex clear```


### chatSchema

Configure how AquariusProxy parses public chats and whispers.



Correct schemas are needed for chat relay and chat based features to work correctly.



Schemas have the following special tokens:

* $s -> Chat/whisper sender, player name

* $r -> Whisper receiver, player name

* $m -> Message, text content of the chat/whisper

* $w -> Wildcard, any varying text, e.g. a role prefix `[ADMIN] rfresh2: test message`



Example 2b2t chat schema:

* public chat: `<$s> $m`

* whisper inbound: `$s whispers: $m`

* whisper outbound: `to $r: $m`



You can configure different schemas for different servers based on the server address.



Server address is without port, e.g. `2b2t.org` or `192.168.0.5`

**Usage**

  ```chatSchema set <publicChat/whisperInbound/whisperOutbound> <serverAddress> <schema>```

  ```chatSchema preset <serverAddress> <2b2t/essentials>```

  ```chatSchema del <serverAddress>```

  ```chatSchema list```


### clientConnection

Manages the connection configuration from AquariusProxy to the destination MC server.

**Usage**

  ```clientConnection autoConnect on/off```

  ```clientConnection proxy on/off```

  ```clientConnection proxy type <type>```

  ```clientConnection proxy host <host>```

  ```clientConnection proxy port <port>```

  ```clientConnection proxy user <user>```

  ```clientConnection proxy password <password>```

  ```clientConnection proxy auth clear```

  ```clientConnection bindAddress <address>```

  ```clientConnection timeout on/off```

  ```clientConnection timeout <seconds>```

  ```clientConnection ping packetInterval <seconds>```

  ```clientConnection keepAlive mode <passthrough/independent>```

  ```clientConnection keepAlive queueTimeout <ms>```


### commandConfig

Configures AquariusProxy command prefixes and settings.

**Usage**

  ```commandConfig discord prefix <string>```

  ```commandConfig ingame on/off```

  ```commandConfig ingame slashCommands on/off```

  ```commandConfig ingame slashCommands replaceServerCommands on/off```

  ```commandConfig ingame slashCommands prioritizeServerCommands on/off```

  ```commandConfig ingame slashCommands suggestions on/off```

  ```commandConfig ingame prefix <string>```

  ```commandConfig ingame allowWhitelistedToUseAccountOwnerCommands on/off```


### database

Configures the database module used by https://api.2b2t.vc



This is disabled by default - no AquariusProxy users contribute or collect data

**Aliases:** `db`

**Usage**

  ```database on/off```

  ```database host <host>```

  ```database port <port>```

  ```database username <username>```

  ```database password <password>```

  ```database lock postgres/redis```

  ```database redis address <address>```

  ```database redis username <username>```

  ```database redis password <password>```

  ```database queueWait on/off```

  ```database queueLength on/off```

  ```database publicChat on/off```

  ```database joinLeave on/off```

  ```database deathMessages on/off```

  ```database restarts on/off```

  ```database playerCount on/off```

  ```database tablist on/off```

  ```database playtime on/off```

  ```database time on/off```

  ```database stash on/off  (stash system tables)```

  ```database stash setup  (localhost quickstart: defaults + enable + start)```


### debug

Debug settings for features in testing or for use in development.

**Usage**

  ```debug sync inventory```

  ```debug sync chunks```

  ```debug clearEffects```

  ```debug kickDisconnect on/off```

  ```debug dc```

  ```debug debugLogs on/off```

  ```debug chunkCacheFullbright on/off```

  ```debug defaultClientRenderDistance <int>```

  ```debug lockFile on/off```

  ```debug uploadLog```

  ```debug uploadDebugLog```

  ```debug uploadLauncherLog```

  ```debug passthroughResourcePacks on/off```


### discord

Manages the Discord bot's configuration.



The relay is configured using the `chatRelay` command

**Usage**

  ```discord on/off```

  ```discord channel <channel ID>```

  ```discord token <token>```

  ```discord role <role ID>[,<role ID>...]```

  ```discord role add <role ID>```

  ```discord role del <role ID>```

  ```discord relayChannel <channelId>```

  ```discord manageProfileImage on/off```

  ```discord manageNickname on/off```

  ```discord manageDescription on/off```

  ```discord managePresence on/off```

  ```discord showNonWhitelistIP on/off```

  ```discord ignoreOtherBots on/off```

  ```discord ignoreWebhooks on/off```


### displayCoords

Configures whether the discord bot's messages should display coordinates. Only usable by account owner(s).

**Aliases:** `coords`

**Usage**

  ```displayCoords on/off```


### friend

Manage the friend list.

Friends change behavior for various modules like VisualRange, KillAura, and AutoDisconnect

**Aliases:** `f`

**Usage**

  ```friend add/del <player>```

  ```friend addAll <player 1>,<player 2>...```

  ```friend list```

  ```friend clear```


### jvmArgs

Configures AquariusProxy's JVM arguments used by the launcher.



By default, this is empty and a set of default JVM arguments are used.



The primary arg to configure is `-Xmx` which sets the maximum memory heap size.



The default `-Xmx` used by the launcher depends on the `java` or `linux` release channel:

* `java`: 300M

* `linux`: 225M



You should only need to increase this if the server view distance is > 15.



Be warned, changing this setting can cause AquariusProxy to be unable to restart. You will need to manually

edit the `launch_config.json` to fix this if that happens.

**Usage**

  ```jvmArgs reset```

  ```jvmArgs get```

  ```jvmArgs setXmx <megabytes>```

  ```jvmArgs set <args>```


### kick

Kicks all players or a specific player. Only usable by account owners.

**Usage**

  ```kick```

  ```kick <player>```


### members

Configures the read-only Discord members channel.



A second channel that mirrors a curated, coordinate-scrubbed subset of notifications

(online, offline, queue, prio, pearl-pulled) for non-admin members. RBAC-gated: the channel has an

audience role, and each notice + sensitive detail (coords, proxy IP) has a minimum role. A notice

shows only when the audience role is at least the notice's role; sensitive fields are stripped below

their threshold. Commands are never accepted here — that stays the admin channel.



Ships off. Set the channel and audience, then turn it on. Restrict who can see the channel using

Discord's own per-role channel permissions.

**Usage**

  ```members on/off```

  ```members channel <channelId>```

  ```members audience <role>```

  ```members notice <online|offline|queue|prio|pearlpull|visualrange> <role|off>```

  ```members coords <role>```

  ```members proxyip <role>```

  ```members visualrangecoords on/off```

  ```members panel```


### pearlchannel

A Discord channel where members pull their own pearls with slash commands.



Members link a Minecraft account with `/link` and whisper the code to the bot in game. `/pearl` then

pulls their pearl while that account is online. Everybody with one of the listed roles can link and

pull, but only their own pearls. To pull for somebody else, use `pearlplus load <name> <id>` here.

**Usage**

  ```pearlchannel on/off```

  ```pearlchannel channel <channelId>```

  ```pearlchannel role add/del <roleId>```

  ```pearlchannel maxAccounts <1-25>```

  ```pearlchannel cooldown <seconds>```

  ```pearlchannel links```

  ```pearlchannel unlink <minecraftName>```

  ```pearlchannel unlinkUser <discordUserId>```

  ```pearlchannel panel```


### perms

Role-based access control: roles, user assignments, and API tokens (replaces the whitelist).

**Usage**

  ```perms enable <on/off>            (turn RBAC on/off; replaces the whitelist while on)```

  ```perms api <on/off>               (token-authorized HTTP command API)```

  ```perms api host <ip>              (bind address; 0.0.0.0 to expose — firewall it)```

  ```perms api port <n>```

  ```perms api rpm <n>                (rate limit per token; 0 = unlimited)```

  ```perms status```

  ```perms reload                     (re-sync RBAC modules from config)```

  ```perms user list```

  ```perms user add <name> <role>     (resolve + assign a role)```

  ```perms user role <name> <role>```

  ```perms user remove <name>```

  ```perms user mode <name> <control|spectate>```

  ```perms user grant <name> <perm>   (e.g. group.combat, module.killaura)```

  ```perms user ungrant <name> <perm>```

  ```perms user deny <name> <perm>```

  ```perms user undeny <name> <perm>```

  ```perms user info <name>```

  ```perms token issue <name>         (prints the token once)```

  ```perms token revoke <name> <index>```

  ```perms role list```

  ```perms group list```

  ```perms migrate [apply]            (import the legacy whitelist + spectators; dry-run unless 'apply')```

  ```perms export                     (JSON snapshot for the mod GUI; token counts only, no hashes)```

  ```perms panel                      (post the interactive Discord control panel)```


### plugins

Configures the AquariusProxy plugin manager.



Plugins are user-created add-ons that add modules and commands.



Plugins are only supported on the `java` release channel.

**Aliases:** `plugin`

**Usage**

  ```plugins on/off```

  ```plugins list```

  ```plugins download <url>```

  ```plugins remove <pluginId>```


### reconnect

Disconnect and reconnects from the destination MC server.



Can be used to perform a reconnect "queue skip" on 2b2t

**Usage**

  ```reconnect```


### channel

Configures the current AutoUpdater release channel.



The release channel is a combination of a platform (java, linux or windows) and a Minecraft protocol version.

Append `pre` to opt into release-candidate prereleases, or `dev` to opt into unversioned dev builds

published from dev/* branches (untested, no version bump per build).

**Aliases:** `release` / `releaseChannel`

**Usage**

  ```channel list```

  ```channel set <platform> <minecraft version>```

  ```channel set <platform> <minecraft version> pre```


### server

Change the MC server AquariusProxy connects to.

**Usage**

  ```server <IP>```

  ```server <IP> <port>```

  ```server ping <IP>```

  ```server ping <IP> <port>```


### serverConnection

Configures the MC server hosted by Aquarius and players' connections to it



The `proxyIP` is the IP players should connect to. This is purely informational.



The `port` argument changes the port the AquariusProxy MC server listens on



`upnp` will try to open the port to the public internet, useful for self-hosting on a home network



The `ping` arguments configure the server list ping response AquariusProxy sends to players.

`onlinePlayers` = MC profiles of players

`onlinePlayerCount` = number of players connected

`maxPlayers` = number of players that can connect

`lanBroadcast` = LAN server broadcast

`log` = logs pings



The `timeout` arguments configures how long until players are kicked due no packets being received.

**Usage**

  ```serverConnection proxyIP <ip>```

  ```serverConnection port <port>```

  ```serverConnection upnp on/off```

  ```serverConnection ping on/off```

  ```serverConnection ping onlinePlayers on/off```

  ```serverConnection ping onlinePlayerCount on/off```

  ```serverConnection ping maxPlayers <int>```

  ```serverConnection ping lanBroadcast on/off```

  ```serverConnection ping log on/off```

  ```serverConnection enforceMatchingConnectingAddress on/off```

  ```serverConnection timeout on/off```

  ```serverConnection timeout <seconds>```

  ```serverConnection autoConnectOnLogin on/off```

  ```serverConnection updateServerIcon on/off```

  ```serverConnection chatSigning mode <disguised/passthrough/system>```

  ```serverConnection preferLoginAsController on/off```


### shutdown

Shuts down AquariusProxy, without letting the launcher restart it.

**Aliases:** `exit`

**Usage**

  ```shutdown```


### sixb6ttpa

Manage the whitelist for 6b6t /tpa auto-accept (SixB6TTpaAutoAccept).



Only names on this whitelist are auto-accepted with "/tpy <name>" -- 6b6t delivers

player chat as a system message too, so an un-whitelisted name is never trusted just

because a request-shaped line named it.

**Usage**

  ```sixb6ttpa add <name>```

  ```sixb6ttpa del <name>```

  ```sixb6ttpa list```


### spectatorEntity

Changes the current spectator entity. Only usable by spectators

**Aliases:** `e`

**Usage**

  ```spectatorEntity```

  ```spectatorEntity <entity>```


### entityToggle

Toggles the visibility of spectator entities. Only usable by spectators.

**Aliases:** `etoggle`

**Usage**

  ```entityToggle```


### playerCam

Toggles spectators between player and entity cameras. Only usable by spectators

**Usage**

  ```playerCam```


### terminal

Configures the AquariusProxy interactive terminal.



All subcommands only usable from the terminal.

**Usage**

  ```terminal autoCompletions on/off```

  ```terminal logToDiscord on/off```

  ```terminal logChatMessages on/off```

  ```terminal logOnlyQueuePositionUpdates on/off```


### theme

Changes the color theme of alerts and messages.



Use `theme list` to see available colors.



Where Colors Are Used:

  * Primary: Most embeds and command responses if not an error.

  * Success: General "this worked" responses, server join, and friends

  * Error: Error responses, server leave, and enemies

  * In Queue: The proxy is in queue, reconnecting, or is in a transitional state

**Aliases:** `color`

**Usage**

  ```theme list```

  ```theme primary <color>```

  ```theme success <color>```

  ```theme error <color>```

  ```theme inQueue <color>```


### transfer

Transfers connected players to a destination MC server.



If no player is specified, all currently connected players will be transferred.

If no port is specified, it will be looked up via DNS, or default to 25565.

**Usage**

  ```transfer <address>```

  ```transfer <address> <playerName>```

  ```transfer <address> <port>```

  ```transfer <address> <port> <playerName>```


### unsupported

Unsupported settings that cause critical security issues.



Do not use edit these unless you absolutely understand what you are doing.



No user support will be provided if you modify any of these settings.



All subcommands are only usable from the terminal.

**Usage**

  ```unsupported whitelist on/off```

  ```unsupported spectatorWhitelist on/off```

  ```unsupported allowOfflinePlayers on/off```

  ```unsupported auth type offline```

  ```unsupported auth offlineUsername <username>```

  ```unsupported auth crackedLoginPassword <password>```

  ```unsupported auth offlineUUID <uuid>```

  ```unsupported auth offlineUUID clear```



## Info Commands

### connectionTest

Tests whether this proxy or another MC server is accessible from the public internet.



If the test succeeds, that means other people can connect.



If the test fails, either the `proxyIP` setting is not set to a public IP address or your instance is not

exposed on the public internet.



To configure the `proxyIP` use the `help serverConnection` command



On a VPS this is usually due to a firewall needing to be disabled.



On a home PC you would need both disable any firewall and configure port forwarding in your router.

**Usage**

  ```connectionTest```

  ```connectionTest <address>```

  ```connectionTest testOnStart on/off```


### discordNotifications

Configures various discord notifications regarding player and proxy connections, deaths, and more.

**Aliases:** `alerts` / `notifications`

**Usage**

  ```discordNotifications role set <roleId>```

  ```discordNotifications role reset```

  ```discordNotifications connect mention on/off```

  ```discordNotifications online mention on/off```

  ```discordNotifications disconnect mention on/off```

  ```discordNotifications startQueue mention on/off```

  ```discordNotifications death mention on/off```

  ```discordNotifications serverRestart mention on/off```

  ```discordNotifications loginFailed mention on/off```

  ```discordNotifications clientConnect mention on/off```

  ```discordNotifications clientDisconnect mention on/off```

  ```discordNotifications spectatorConnect mention on/off```

  ```discordNotifications spectatorDisconnect mention on/off```

  ```discordNotifications nonWhitelistedConnect mention on/off```

  ```discordNotifications mcVersionMismatchWarning on/off```

  ```discordNotifications prio mention on/off```

  ```discordNotifications jobs on/off```

  ```discordNotifications jobs mention on/off```


### inventory

Show and interact with the player's inventory or containers.

**Aliases:** `inv`

**Usage**

  ```inventory```

  ```inventory show```

  ```inventory hold <slot>```

  ```inventory swap <from> <to>```

  ```inventory drop <slot>```

  ```inventory drop stack <slot>```

  ```inventory close```

  ```inventory withdraw```

  ```inventory deposit```

  ```inventory click <left/right> <slot>```

  ```inventory button <buttonId>```

  ```inventory actionDelayTicks <ticks>```

  ```inventory ncpStrict on/off```

  ```inventory autoCloseOpenContainers on/off```

  ```inventory autoCloseOpenContainers delaySeconds <seconds>```


### license

Displays the software license and information about your legal rights

**Usage**

  ```license```


### map

Generate and render map images.

Map ID's to render must be cached during the current session

Generated maps can optionally be aligned to the vanilla map grid, or generated with a custom view distance.

Generated maps cannot be larger than what chunks are currently cached in the proxy

**Usage**

  ```map render <mapId>```

  ```map render all```

  ```map generate```

  ```map generate align```

  ```map generate <viewDistance>```


### packetLog

Logs packets that are sent/received. Requires account owner permissions.



`client` -> packets between Zenith and destination MC server

`server` -> packets between players and Zenith



If a filter is set, only packets matching the filter will be logged.

Filters are always lowercase, but matched case-insensitive.



`logLevelDebug` -> toggles the logger level between INFO and DEBUG



To enable the debug log: `debug debugLogs on`

And to enable debug log in the terminal: `debug terminalDebugLogs on`

**Usage**

  ```packetLog on/off```

  ```packetLog client on/off```

  ```packetLog server on/off```

  ```packetLog filter add/del <string>```

  ```packetLog filter list```

  ```packetLog filter clear```

  ```packetLog logLevelDebug on/off```


### playtime

Gets the playtime of a player on 2b2t using https://api.2b2t.vc/

**Aliases:** `pt`

**Usage**

  ```playtime <playerName>```


### queueStatus

Gets the current 2b2t queue length and wait ETA

**Aliases:** `queue` / `q`

**Usage**

  ```queueStatus```

  ```queueStatus refresh```

  ```queueStatus refresh interval <minutes>```

  ```queueStatus refresh eta on/off```

  ```queueStatus refresh whileNotOn2b2t on/off```


### queueWarning

Configure warnings sent when 2b2t queue positions are reached.



The list of queue positions to send the warnings can be configured, each with an optional mention.

**Usage**

  ```queueWarning on/off```

  ```queueWarning list```

  ```queueWarning clear```

  ```queueWarning add <position>```

  ```queueWarning add <position> mention```

  ```queueWarning del <position>```


### raycast

Debug testing command. Gets the block or entity the player is currently looking at.

**Usage**

  ```raycast```


### seen

Gets the first and last times a player was seen on 2b2t using https://api.2b2t.vc

**Aliases:** `firstseen` / `lastseen`

**Usage**

  ```seen <playerName>```


### stats

Gets the 2b2t stats of a player using https://api.2b2t.vc

**Usage**

  ```stats <playerName>```


### tablist

Prints the current MC server's player list

**Aliases:** `tab`

**Usage**

  ```tablist```

  ```tablist header```


### waypoints

Save and manage waypoints.



Waypoints can be used as pathfinder goals:

`b goto <waypointId>`

`b click <left/right> <waypointId>`

**Usage**

  ```waypoints add <id>```

  ```waypoints add <id> <x> <y> <z>```

  ```waypoints add <id> <dimension> <x> <y> <z>```

  ```waypoints del <id>```

  ```waypoints clear```

  ```waypoints list```


### jobs

Shows what the bot is working on, and how its last jobs ended: finished, or stopped early and why.



Covers crafting, enchanting, renaming, kits, bundles, trading, rolling villagers, building, highways,

mining, stash scans, orders, regears, pearl drops and trips.



Discord messages about it: `discordNotifications jobs on/off`

**Usage**

  ```jobs```



## Module Commands

### actionLimiter

Limits player actions and movements.



Players who login with the same account as the one used by AquariusProxy will be immune to these restrictions.



If the movement limits are reached by a player, they will be disconnected while the proxy account will stay logged in.



Other limits do not disconnect players and instead cancel the actions.

**Aliases:** `al`

**Usage**

  ```actionLimiter on/off```

  ```actionLimiter allowMovement on/off```

  ```actionLimiter movementDistance <distance>```

  ```actionLimiter movementHome <x> <z>```

  ```actionLimiter movementMinY <y>```

  ```actionLimiter allowInventory on/off```

  ```actionLimiter allowBlockBreaking on/off```

  ```actionLimiter allowInteract on/off```

  ```actionLimiter allowEnderChest on/off```

  ```actionLimiter allowUseItem on/off```

  ```actionLimiter allowBookSigning on/off```

  ```actionLimiter allowChat on/off```

  ```actionLimiter allowServerCommands on/off```

  ```actionLimiter allowRespawn on/off```

  ```actionLimiter itemsBlacklist on/off```

  ```actionLimiter itemsBlacklist add/del <item>```

  ```actionLimiter itemsBlacklist addAll <item 1>,<item 2>...```

  ```actionLimiter itemsBlacklist clear```

  ```actionLimiter itemsBlacklist list```


### activeHours

Set times for AquariusProxy to automatically connect at.



By default, 2b2t's queue wait ETA is used to determine when to log in.

The connect will occur when the current time plus the ETA is equal to a time set.



If Queue ETA calc is disabled, connects will occur exactly at the set times instead.



 Time zone Ids ("TZ Identifier" column): https://w.wiki/A2fd

 Time format: hh:mm, Examples: 1:42, 14:42, 14:01

**Usage**

  ```activeHours on/off```

  ```activeHours timezone <timezone ID>```

  ```activeHours add/del <time>```

  ```activeHours status```

  ```activeHours whilePlayerConnected on/off```

  ```activeHours queueEtaCalc on/off```

  ```activeHours fullSessionUntilNextDisconnect on/off```


### antiAFK

Configures the AntiAFK module.



To avoid being kicked on 2b2t the only required action is swing OR walk.



The walk action will move the player roughly in a square shape. To avoid falling down any ledges, enable safeWalk



For delay settings, 1 tick = 50ms

**Aliases:** `afk`

**Usage**

  ```antiAFK on/off```

  ```antiAFK rotate on/off```

  ```antiAFK rotate delay <ticks>```

  ```antiAFK swing on/off```

  ```antiAFK swing delay <ticks>```

  ```antiAFK walk on/off```

  ```antiAFK walk delay <ticks>```

  ```antiAFK safeWalk on/off```

  ```antiAFK walkDistance <ticks>```

  ```antiAFK jump on/off```

  ```antiAFK jump onlyInLiquid on/off```

  ```antiAFK jump delay <ticks>```

  ```antiAFK sneak on/off```

  ```antiAFK sneak delay <ticks>```


### antiKick

AntiKick kicks players controlling the proxy client if they are inactive for a set amount of time.



Inactivity is defined as not moving, fishing, or swinging - which are what prevents 2b2t from kicking players.

**Usage**

  ```antiKick on/off```

  ```antiKick playerInactivityKickMins <minutes>```

  ```antiKick minWalkDistance <blocks>```


### antiLeak

Configures the AntiLeak module. Cancels chat packets that could leak your coordinates.

i.e. due to inputting incorrect baritone commands, sharing waypoints, etc.



rangeCheck -> only cancels if the numbers in the chat message are within a range of your current coordinates.

rangeFactor -> How near the coordinates in your chat have to be to actual coords to be cancelled.



Equation: `actualCoord / rangeFactor < chatCoord < actualCoord * rangeFactor`

Example: If your coordinates are [500, 800], rangeFactor=10 will cancel if the chat contains a number between 50-5000 or 80-8000.

**Usage**

  ```antiLeak on/off```

  ```antiLeak rangeCheck on/off```

  ```antiLeak rangeFactor <number>```


### boat

Drive a boat the bot is already seated in (a controlling player must mount it first).

Simulates Minecraft boat physics server-side and reports it via MoveVehicle.

**Usage**

  ```boat mount               (right-click the nearest empty boat to seat the bot, then arm control)```

  ```boat on/off              (enable/disable boat control)```

  ```boat goto <x> <z>        (autopilot: route around land to the coords, then stop)```

  ```boat avoid <on|off>      (route around land vs. steer straight at the target; default on)```

  ```boat radius <8-256>      (A* search window half-size in blocks; default 64)```

  ```boat fwd                 (manual: hold forward)```

  ```boat back                (manual: hold reverse)```

  ```boat left                (manual: hold turn left)```

  ```boat right               (manual: hold turn right)```

  ```boat fwdleft / fwdright  (manual: forward while turning)```

  ```boat stop                (release manual input / cancel goto; stays enabled)```


### aquariusminer

AFK quarry miner. Clears one chunk at a time within a Y band, spiralling

outward from where the bot is when enabled. Short alias: .aqm

**Aliases:** `aqm`

**Usage**

  ```aquariusminer on/off```

  ```aquariusminer minY <y>```

  ```aquariusminer maxY <y>```

  ```aquariusminer here <length> <width>  (length forward, width right, from bot pos+facing)```

  ```aquariusminer area unlimited```

  ```aquariusminer area chunks <width> <length>```

  ```aquariusminer area anchor <center/corner>```

  ```aquariusminer area corners <x1> <z1> <x2> <z2>```

  ```aquariusminer area loaded  (search the chunks loaded at start; stops when mined out)```

  ```aquariusminer mode area/ore  (strip-mine vs tunnel to ore)```

  ```aquariusminer tool fortune/silk  (ore: break for drops vs collect the block)```

  ```aquariusminer ore add <block> | remove <block> | list | clear | reset```

  ```aquariusminer autokeep on/off  (ore: derive the keep list from targets+tool)```

  ```aquariusminer echestminy <y>  (lowest Y to place the field ender chest)```

  ```aquariusminer keep add <item> | remove <item> | list | clear | reset```

  ```aquariusminer cave on/off```

  ```aquariusminer legit on/off  (break only blocks in line of sight)```

  ```aquariusminer reach <blocks>  (legit reach; lower = closer, better pickup; ~4.5 vanilla)```

  ```aquariusminer sprint on/off  (faster repositioning; off/on to apply)```

  ```aquariusminer fullstacks on/off```

  ```aquariusminer freeslots <n>  (store margin when full-stacks is off)```

  ```aquariusminer dryrun on/off  (log echest shulkers + abort, no pull/store)```

  ```aquariusminer badfood on/off```

  ```aquariusminer autodc on/off```

  ```aquariusminer pauseplayer on/off```

  ```aquariusminer restock on/off```

  ```aquariusminer shovel on/off```

  ```aquariusminer food on/off | food count <n> | food min <n>```

  ```aquariusminer clearbox <size>```

  ```aquariusminer layer <blocks>```

  ```aquariusminer verify on/off | verify retries <n>```

  ```aquariusminer collect on/off | collect seconds <n>```

  ```aquariusminer light on/off | light level <1-14>  (place lights where it is darker than this)```

  ```aquariusminer light item add <item> | remove <item> | list```

  ```aquariusminer light restock on/off | light count <n> | light min <n>  (from a shulker with lights in the ender chest)```

  ```aquariusminer skeletons on/off | skeletons range <blocks>  (stop and fight skeletons in sight: bow, or sword)```

  ```aquariusminer sort on/off | sort min <stacks>  (one kind of block per shulker, several shulkers per stop)```

  ```aquariusminer scan```

  ```aquariusminer sniff on/off | dump | clear | 1s | 3s | 5s | 10s```

  ```aquariusminer sniff live on/off | body on/off | dir in/out/both```

  ```aquariusminer sniff filter <text>/off | template <name>/list/off```

  ```aquariusminer deposit on/off```

  ```aquariusminer deposit chest add <x> <y> <z> | clear```

  ```aquariusminer deposit supply add <x> <y> <z> | clear```

  ```aquariusminer deposit refill on/off | empties <n> | maxdist <blocks>```

  ```aquariusminer panel  (post an interactive miner panel to Discord: mode/area dropdowns + toggles + bounds modal + run/scan)```


### regear

Resupply from a kit shulker in an ender chest: place/open the echest, pull the named

kit shulker, empty it, return it, then gear up. One-shot. Short alias: .rg

**Aliases:** `rg`

**Usage**

  ```regear on/off```

  ```regear name <text>  (custom name of the kit shulker)```

  ```regear color <name>/off  (match the kit shulker by colour instead)```

  ```regear contents on/off  (match the kit by its contents: elytra+fireworks+kit items, any name/colour)```

  ```regear scanradius <n>  (fallback: find a placed echest within n blocks)```

  ```regear armor on/off  (equip the kit's armor on finish)```

  ```regear totem on/off  (put a totem in the offhand on finish)```

  ```regear return on/off  (return the emptied shulker to the echest)```

  ```regear pauseplayer on/off```

  ```regear once on/off  (toggle the module off after a successful regear)```

  ```regear ghost on/off  (open containers through walls/no-LOS within ghostreach)```

  ```regear ghostreach <n>  (max blocks for a ghost-hand open; 2b2t tolerates ~6)```

  ```regear relocate on/off  (self-kill to respawn until open sky + a reachable echest)```

  ```regear skyclearance <n>  (air blocks above head required to count as open sky)```

  ```regear relocateattempts <n>  (max self-kills before giving up)```

  ```regear panel  (post an interactive Regear panel to Discord: match-mode dropdown + toggles + kit/threshold modals + run)```


### kit

Manage named kit profiles shared by spawn-regear / nether-flight gear-up / e-bounce resupply.

**Usage**

  ```kit list```

  ```kit add <name>     del <name>     <name>  (show)```

  ```kit <name> shulker <text>   <name> color <text>   <name> match <name|color|contents|elytracount>```

  ```kit <name> elytracount <n>   <name> elytraonly on/off   <name> elytratarget <n>```

  ```kit <name> equiparmor on/off   <name> equipelytra on/off   <name> totem on/off   <name> return on/off```

  ```kit <name> elytras <n>   fireworks <n>   totems <n>   egaps <n>   echests <n>```


### kitmaker

Mass-produce kit shulkers from a template chest + a floor-level chest layout. Reads the

example kit, auto-classifies nearby ground containers, then fills + deposits kits. Alias: .km

**Aliases:** `km`

**Usage**

  ```kitmaker on/off```

  ```kitmaker template <x> <y> <z>  (a PLACED shulker box read in place, OR a chest holding an example shulker)```

  ```kitmaker template auto  (no coords: auto-detect the nearest placed shulker box near the bot as the template)```

  ```kitmaker scanradius <n>  (container discovery radius, default 20)```

  ```kitmaker floorband <down> <up>  (accept containers feetY-down .. feetY+up; under-floor excluded)```

  ```kitmaker match loose/smart/exact```

  ```kitmaker enchantlevels on/off  (smart match: ignore enchant levels)```

  ```kitmaker maxkits <n>  (0 = until shulkers/materials run out)```

  ```kitmaker fillmode shulker/bundle  (set the ACTIVE kit's container: place-a-shulker vs fill-a-bundle in-inventory)```

  ```kitmaker partial on/off  (build a kit even if sources can't fully fill it; missing slots left empty)```

  ```kitmaker pauseplayer on/off```

  ```kitmaker autodc on/off  (disconnect when done)```

  ```kitmaker status  (print the discovered layout)```

  ```kitmaker panel  (post an interactive kit-maker panel to Discord: match dropdown + toggles + template/scan modals + run)```

  ```kitmaker bundle <slot> add <item> <count>  (active kit: put items in the bundle at that shulker slot)```

  ```kitmaker bundle <slot> clear  /  bundle <slot> list```


### stashscanner

Read-only stash census: walk storage containers, read each shulker's contents, classify it as

a kit and snapshot it to Postgres. Never breaks/places. Requires the stash database. Alias: .ss

**Aliases:** `ss`

**Usage**

  ```stashscanner on/off | scan  (start a scan)```

  ```stashscanner mode region/list```

  ```stashscanner region <x> <y> <z> <radius>  (0 0 0 = use the bot's feet)```

  ```stashscanner band <down> <up>  (Y band around the origin)```

  ```stashscanner dryrun on/off```

  ```stashscanner seed [path]  (load kits.json into the catalog; default the bundled example)```

  ```stashscanner dump  (print unknown signatures to label)```

  ```stashscanner status```


### orderfiller

Payment-gated order picker: pop a paid job, withdraw the reserved kit shulkers and deposit them

into the order's outgoing chest, then post a manifest. Never breaks/places. Alias: .of

**Aliases:** `of`

**Usage**

  ```orderfiller on/off```

  ```orderfiller pause / resume```

  ```orderfiller maxpertrip <n>```

  ```orderfiller partial on/off  (allow partial fills)```

  ```orderfiller manifestchannel <id>  (Discord channel for the manifest; empty = main)```

  ```orderfiller test <order_id>  (manually dispatch a paid order without Redis)```

  ```orderfiller status```


### order

Stash order intake + manifest (native, payment-gated). Place orders, view the catalog/stock,

register outgoing chests, and check/cancel orders. Delivery only runs after a paid signal.

**Aliases:** `ord`

**Usage**

  ```order catalog | stock```

  ```order <kit:qty> [kit:qty ...]   (place an order; soft-holds stock, awaits payment)```

  ```order status <order_id> | cancel <order_id>```

  ```order paid <order_id> [ref]     (admin/test: mark paid + enqueue the fill)```

  ```order outgoing <x> <y> <z> [label]   (admin: register a pickup chest)```


### enchanter

Auto-build max-template gear in an anvil station. Auto-discovers the anvil pillar + chests

(gear input, enchanted-book sources, finished output) within a radius, then applies a built-in

max template to each item using the cheapest anvil combine order. Alias: .enc

**Aliases:** `enc`

**Usage**

  ```enchanter on/off```

  ```enchanter scan  (re-discover the station layout; with the module off, scan only and report)```

  ```enchanter radius <n>  (container/anvil discovery radius, max 32)```

  ```enchanter band <down> <up>  (Y range +/- feet to scan, default 3/3)```

  ```enchanter variant <group> <choice>  (e.g. sword_damage smite, tool_yield silk_touch)```

  ```enchanter curse <family> <vanishing|binding> on/off  (per-family curse opt-in; never on by default)```

  ```enchanter templates  (print the resolved max templates)```

  ```enchanter max <n>  (stop after n items, 0 = until input empty)```

  ```enchanter skipmissing on/off  (build without template enchants that have no book in the station, instead of pausing)```

  ```enchanter xp on/off  (throw XP bottles from the bottle chest to fund the anvil)```

  ```enchanter xpbuffer <levels>  (top up to step-cost + this before each anvil step)```

  ```enchanter xpreserve <n>  (bottles to keep carried)```

  ```enchanter pace <action> <settle> <fill> <anvil>  (tick delays)```

  ```enchanter pauseplayer on/off```

  ```enchanter autodc on/off  (disconnect when done)```

  ```enchanter status  (print the discovered layout + progress)```

  ```enchanter panel  (post an interactive enchanter panel to Discord: toggles + scan/XP modals + run)```


### villagerRoller

Re-rolls villager trades: breaks and replaces the workstation of a villager that has never traded until it

offers something on the wanted list, then goes on to the next villager.



Villagers that have traded, or that already sell something wanted, are left alone. A found trade is bought

once if the bot carries the price, so the villager keeps it.

Carry a spare workstation and an axe, and stand next to the villagers.

**Aliases:** `roller`

**Usage**

  ```villagerRoller on/off```

  ```villagerRoller want <enchantment or item>  (highest level, any price, one villager)```

  ```villagerRoller want <enchantment or item> <level, 0 = highest> <maxPrice> <villagers>```

  ```villagerRoller want <enchantment or item> level/price/villagers <n>  (change one of them)```

  ```villagerRoller want <enchantment or item> on/off```

  ```villagerRoller want del <enchantment or item>```

  ```villagerRoller want clear```

  ```villagerRoller list  (wanted list and finds)```

  ```villagerRoller offers  (everything that can be asked for)```

  ```villagerRoller workstation <block>  (lectern = books, fletching_table = sticks, ...)```

  ```villagerRoller scan  (which villagers would be rolled; touches nothing)```

  ```villagerRoller force <x> <y> <z>  (roll the villager at this workstation even if it sells a good book)```

  ```villagerRoller radius <blocks>```

  ```villagerRoller station add <x> <y> <z>  (roll only these workstations)```

  ```villagerRoller station del <x> <y> <z>```

  ```villagerRoller station clear  (back to every workstation in the radius)```

  ```villagerRoller found del <villager uuid>  (allow rolling that villager again)```

  ```villagerRoller found clear```

  ```villagerRoller lock on/off  (buy a found trade once so the villager keeps it)```

  ```villagerRoller keepGood on/off  (leave villagers alone that already sell a max-level book)```

  ```villagerRoller maxRolls <n>  (per villager, 0 = no limit)```

  ```villagerRoller retry <ticks> <tries>  (click again when the server doesn't answer)```

  ```villagerRoller jobTimeout <seconds>```

  ```villagerRoller pausePlayer on/off```

  ```villagerRoller notify on/off  (Discord message for every find)```

  ```villagerRoller autoDc on/off  (disconnect when finished)```

  ```villagerRoller status```


### autocraft

Crafts items up to a target count using every 1.21.4 crafting recipe. Uses the inventory 2x2 grid when it can,

a crafting table otherwise (finds one nearby, or places a carried one). Crafts missing intermediates

(logs -> planks -> sticks), pulls ingredients from nearby chests, and sizes every batch so nothing overflows.

Output to the inventory, a chest, or shulker boxes placed, filled and stored in that chest.

**Aliases:** `autocrafter` / `craft`

**Usage**

  ```autocraft on/off```

  ```autocraft add <item> <count>  (craft until there are <count>)```

  ```autocraft add banner <design> <count>  /  add shield <design> <count>  (designs: .banner)```

  ```autocraft del banner <design>  /  del shield <design>  /  del <exact key from list>```

  ```autocraft add firework <design> <count>  (designs: .firework)```

  ```autocraft add map <count>  /  add book <count>  /  add tipped <count>  (copies the carried filled map / written book / lingering potion)```

  ```autocraft add dyed <leather_item> <dye+dye+...> <count>```

  ```autocraft add pot <back> <left> <right> <front> <count>  (brick or sherd names)```

  ```autocraft add trim <armor> <pattern> <material> <count>  (smithing table)```

  ```autocraft add mapzoom  /  add maplock  (one-shot, cartography table, carried map)```

  ```autocraft add potion <effect> [splash|lingering] <count>  (brewing stand; e.g. add potion strong_harming splash 6)```

  ```autocraft potions  (brewable effects and their ingredients)```

  ```autocraft add repair <item|all>  (one-shot: combine damaged unenchanted copies in the grid)```

  ```autocraft add recolor <color> [count|all]  (one-shot: dye shulker boxes of other colours; contents and names are kept)```

  ```autocraft stations on/off  (use stonecutter + smithing recipes, e.g. netherite gear, stone slabs)```

  ```autocraft del <item>```

  ```autocraft clear```

  ```autocraft list```

  ```autocraft keep <item> <count>  (never use an ingredient below this; 0 removes)```

  ```autocraft output <inventory|chest|shulker>```

  ```autocraft outputpos <x> <y> <z>```

  ```autocraft outputpos here  (the chest nearest the bot)```

  ```autocraft sources on/off  (pull ingredients from containers in range)```

  ```autocraft radius <n>```

  ```autocraft reserve <slots>  (inventory slots kept free)```

  ```autocraft recursive on/off  (craft missing intermediates)```

  ```autocraft flight <1-3>  (firework rocket duration)```

  ```autocraft table on/off  (place a carried crafting table if none is nearby)```

  ```autocraft pace <click> <settle> <action>```

  ```autocraft recheck <seconds>  (0 = stop when targets are met)```

  ```autocraft recipes <item>```

  ```autocraft plan <item> <count>  (dry run from the inventory)```

  ```autocraft status```


### rename

Names items at an anvil. Takes matching items from nearby chests (or one input chest), renames each

stack in the anvil, pays the levels itself from a chest of XP bottles, and puts the named items in the

output chest. A whole stack is renamed for one level.

**Aliases:** `renamer` / `namer`

**Usage**

  ```rename on/off```

  ```rename add <item|shulkers|all> <name>  (shulkers = any colour; all = every item in the input chest)```

  ```rename del <item|all>```

  ```rename list```

  ```rename clear```

  ```rename input here  /  input <x> <y> <z>  /  input clear  (only take from this chest)```

  ```rename output here  /  output <x> <y> <z>  /  output clear  (default: the first empty chest found)```

  ```rename max <items>  (stop after this many, 0 = everything; stacks are never split)```

  ```rename radius <n>```

  ```rename xp on/off  (throw XP bottles from a nearby chest for the levels)```

  ```rename xpreserve <bottles>```

  ```rename reserve <slots>  (inventory slots kept free)```

  ```rename pace <action> <settle> <fill>```

  ```rename status```


### sorter

Puts what the bot carries into the chests around it, each thing where it belongs.



What a chest is for comes from a sign on it, an item frame on it, or `chest`:

- items: `oak logs`, `diamonds, emeralds`, or part of a name such as `spruce`

- groups: `ores`, `wood`, `food`, `mob drops` and more, see `groups`

- `everything else`: takes what has no other place

- `unsorted`: the bot takes these things out and puts them away

- `private`: the bot stays out of it



A chest without a sign gets what is already in it. If nothing fits, the bot starts an empty one.

It keeps its tools, weapons, armor, totems, rockets, ender chests and one stack of food.



`pack` does the same and also packs loose items into shulkers, one kind to a shulker. It takes them out of the chests, needs empty shulkers in a chest or in its inventory, and puts the full ones away.

**Aliases:** `sort`

**Usage**

  ```sorter on/off```

  ```sorter pack  (put things away, then pack what is loose into shulkers)```

  ```sorter pack always on/off  (pack every time)```

  ```sorter pack only <items or groups>  /  pack all  (all = everything that stacks)```

  ```sorter pack min <stacks>  (27 = only full shulkers)```

  ```sorter pack leave <stacks>  (leave so many of each item loose)```

  ```sorter room  (what every chest around the bot is for)```

  ```sorter groups```

  ```sorter chest here <what>  /  chest <x> <y> <z> <what>  (like a sign)```

  ```sorter chest here clear  /  chest <x> <y> <z> clear```

  ```sorter keep <item> <count>  (whole stacks. 0 = put it away even if it is gear)```

  ```sorter keep <item> clear```

  ```sorter gear on/off  (keep tools, armor, food and so on)```

  ```sorter contents on/off  (chests without a sign get what is already in them)```

  ```sorter empty on/off  (start empty chests for things without a place)```

  ```sorter collect <radius>  /  collect off  (also pick up what lies on the floor)```

  ```sorter radius <blocks>```

  ```sorter band <down> <up>  (how far below and above the bot)```


### bundlemaker

Crafts bundles from string and leather in the inventory grid and packs empty bundles into holder bundles

(16 to a holder by default). With automate on, it takes string and leather from supply chests and puts

full holders in the output chest, round after round, until the supplies run out.

**Aliases:** `bundles`

**Usage**

  ```bundlemaker on/off```

  ```bundlemaker craft on/off  (craft bundles from string + leather)```

  ```bundlemaker pack on/off  (pack empty bundles into holders)```

  ```bundlemaker perholder <1-16>```

  ```bundlemaker dye <color|off>  (dye every crafted bundle before packing, 1 dye each)```

  ```bundlemaker dyed on/off  (also pack bundles of any colour)```

  ```bundlemaker automate on/off  (supply chests -> craft + pack -> output chest)```

  ```bundlemaker leather here | <x> <y> <z>```

  ```bundlemaker string here | <x> <y> <z>```

  ```bundlemaker dyechest here | <x> <y> <z>```

  ```bundlemaker output here | <x> <y> <z>```

  ```bundlemaker trip <stacks>  (stacks of string and of leather taken per round)```

  ```bundlemaker pace <click> <settle>```

  ```bundlemaker status```


### invprobe

Measures how fast the server takes inventory clicks, container opens and crafting, and checks each run

against the server's own copy of the window (close + reopen). Results go to invprobe-results.txt.

Rates: eN = one click every N ticks, N = N clicks a tick, all = every click in one tick.

Items it moves are moved back; crafts are reversible (ingots <-> blocks) and undone.

**Aliases:** `ip`

**Usage**

  ```invprobe scan  (open each chest/barrel in reach once, list contents + open times)```

  ```invprobe shift <x> <y> <z> <rate>  (chest -> inventory -> chest with shift-clicks)```

  ```invprobe swap <x> <y> <z> <rate>  (hotbar-key swaps)```

  ```invprobe pickup <x> <y> <z> <rate>  (pick up + put down pairs)```

  ```invprobe sweep <x> <y> <z> [shift,swap,pickup]  (each kind at e4 e2 1 2 4 8 all, stops a kind at its first miss)```

  ```invprobe take <x> <y> <z> <item> <stacks>  (test materials into the inventory)```

  ```invprobe putback <x> <y> <z> [item]  (everything taken, or every stack of item, goes back into that chest)```

  ```invprobe burst <x> <y> <z> <clicks> <rate> [quietTicks]  (exact number of swap clicks after a quiet spell, default 100 ticks)```

  ```invprobe recipes [filter]  (the bot's recipe book)```

  ```invprobe recipe <input> <up|down> <clicks> <gapTicks>  (recipe-book clicks at the table: how many the server takes)```

  ```invprobe craft <input> <stack|recipe|drag> <rounds>  (ingots -> blocks for n rounds, then all back)```

  ```invprobe status / results / stop```


### banner

Saved banner designs for the AutoCrafter. A design is <base>|<color>:<pattern>,... (up to 6 layers),

e.g. white|red:stripe_bottom,blue:cross. Heraldic names work too (chief, saltire, bordure...), and so

does a /give command with banner_patterns. Craft them with .autocraft add banner:<name> <count> or

shield:<name> <count>.

**Aliases:** `banners`

**Usage**

  ```banner save <name> <design or /give string>```

  ```banner copy <name>  (from the banner or shield the bot holds/carries)```

  ```banner list```

  ```banner show <name>```

  ```banner del <name>```

  ```banner patterns```


### firework

Saved firework rocket designs for the AutoCrafter: <flight>|<star>;<star>... where a star is

<shape>:<color+color>[:fade=<color+color>][:trail][:twinkle]. Shapes: small_ball, large_ball, star,

creeper, burst. Example: 2|large_ball:red+blue:fade=white:trail;small_ball:green

Craft with .autocraft add firework <name> <count>.

**Aliases:** `fireworks`

**Usage**

  ```firework save <name> <design>```

  ```firework list```

  ```firework show <name>```

  ```firework del <name>```


### autoArmor

Automatically equips the best armor in your inventory

**Usage**

  ```autoArmor on/off```


### autoDisconnect

Configures the AutoDisconnect module.



Every mode and setting requires the module to be enabled to be active.



Modes:



  * Health: Disconnects when health is below a set threshold level

  * Thunder: Disconnects during thunderstorms (i.e. avoid lightning burning down bases)

  * Unknown Player: Disconnects when a player not on the friends list, whitelist, or spectator whitelist is in visual range

  * TotemPop: Disconnects when your totem is popped

Multiple modes can be enabled, they are non-exclusive



Settings non-exclusive to modes:

  * WhilePlayerConnected: If AutoDisconnect should disconnect while a player is controlling the proxy account

  * AutoClientDisconnect: Disconnects when the controlling player disconnects

  * CancelAutoReconnect: Cancels AutoReconnect when AutoDisconnect is triggered. If the proxy account has prio this is ignored and AutoReconnect is always cancelled

**Aliases:** `autoLog`

**Usage**

  ```autoDisconnect on/off```

  ```autoDisconnect health on/off```

  ```autoDisconnect health <integer>```

  ```autoDisconnect thunder on/off```

  ```autoDisconnect unknownPlayer on/off```

  ```autoDisconnect totemPop on/off```

  ```autoDisconnect totemPop minTotemsRemaining <count>```

  ```autoDisconnect whilePlayerConnected on/off```

  ```autoDisconnect autoClientDisconnect on/off```

  ```autoDisconnect cancelAutoReconnect on/off```


### autoDrop

Automatically drop items in player inventory.



Dropping can be configured based on modes:



* `all`: any item

* `whitelist`: only added items

* `blacklist`: any item not added

**Usage**

  ```autoDrop on/off```

  ```autoDrop mode <all/whitelist/blacklist>```

  ```autoDrop add/del <item>```

  ```autoDrop addAll <item1>,<item2>,...```

  ```autoDrop list```

  ```autoDrop clear```

  ```autoDrop delay <ticks>```

  ```autoDrop dropStack on/off```

  ```autoDrop rotation on/off```

  ```autoDrop rotation sync```

  ```autoDrop rotation <yaw> <pitch>```


### autoEat

Automatically eats food when health or hunger is below a set threshold.



Which foods to eat can be configured based on modes:



   * `all`: any food

   * `whitelist`: only added foods

   * `blacklist`: any food not added

**Usage**

  ```autoEat on/off```

  ```autoEat health <int>```

  ```autoEat hunger <int>```

  ```autoEat warning on/off```

  ```autoEat allowUnsafeFood on/off```

  ```autoEat fireProtection on/off   (eat a golden apple for fire res while in lava; enchanted = fire immunity)```

  ```autoEat fireProtectionEnchantedOnly on/off  (off = also eat regular golden apples: Absorption/Regen tank only)```

  ```autoEat mode <all/whitelist/blacklist>```

  ```autoEat add/del <food>```

  ```autoEat addAll <food1>,<food2>,...```

  ```autoEat list```

  ```autoEat clear```


### autoFish

Automatically fishes, both casting and reeling.



AutoFishing will prevent you from being AFK kicked. It's recommended to disable AntiAFK.

**Usage**

  ```autoFish on/off```

  ```autoFish rotation <yaw> <pitch>```

  ```autoFish rotation sync```


### autoMend

Equips items that are both damaged and have the mending enchantment to the offhand.



Can be enabled while at an XP farm to repair items in your inventory.

**Usage**

  ```autoMend on/off```


### autoOmen

Automatically drinks Bad Omen potions in the inventory.



Useful for raid farms on MC 1.21+ servers.



Modes:

* `effectAndRaid`: drink potion when no omen effect or raid is active

* `effect`: drink potion when no omen effect is active

* `constant`: drink potion at a constant interval. By default the delay matches the omen effect length: 100 seconds (2000 ticks)



if `consumeFullOmenStack` is disabled, a single omen potion will be left per stack. Stacks are not combined.

**Usage**

  ```autoOmen on/off```

  ```autoOmen mode <effectAndRaid/effect/constant>```

  ```autoOmen consumeFullOmenStack on/off```

  ```autoOmen constantMode delay <ticks>```


### autoReconnect

Automatically reconnects the bot when it is disconnected.

**Usage**

  ```autoReconnect on/off```

  ```autoReconnect delay <seconds>```

  ```autoReconnect maxAttempts <number>```


### autoReply

Automatically replies to whispers with a custom message.

**Usage**

  ```autoReply on/off```

  ```autoReply cooldown <seconds>```

  ```autoReply message <message>```


### autoRespawn

Automatically respawns the player after dying.

**Usage**

  ```autoRespawn on/off```

  ```autoRespawn delay <milliseconds>```


### autoTotem

Automatically equips a totem from the inventory to the offhand when the bot's health is below a set threshold.

**Usage**

  ```autoTotem on/off```

  ```autoTotem inGame on/off```

  ```autoTotem health <int>```

  ```autoTotem popAlert on/off```

  ```autoTotem popAlert mention on/off```

  ```autoTotem noTotemsAlert on/off```

  ```autoTotem noTotemsAlert mention on/off```


### chatHistory

Caches and sends recent chat history to players and spectators who connect to the proxy.

Includes whispers, chat, and system messages.

**Usage**

  ```chatHistory on/off```

  ```chatHistory seconds <seconds>```

  ```chatHistory maxCount <maxCount>```

  ```chatHistory spectators on/off```


### click

Simulates a click to the block or entity in front of you

**Usage**

  ```click left```

  ```click left target <any/none/entity/block>```

  ```click left hold```

  ```click left hold interval <ticks>```

  ```click right```

  ```click right target <any/none/entity/block>```

  ```click right useItem```

  ```click right useItem <mainHand/offHand>```

  ```click right hold```

  ```click right hold <mainHand/offHand/alternate>```

  ```click right hold interval <ticks>```

  ```click addedBlockReach <float>```

  ```click addedEntityReach <float>```

  ```click hold forceRotation on/off```

  ```click hold forceRotation <yaw> <pitch>```

  ```click hold forceRotation sync```

  ```click hold sneak on/off```

  ```click hold target <any/none/entity/block>```

  ```click stop```


### coordObf

Obfuscates actual coordinates to players and spectators.



Designed specifically for 2b2t, to let players you don't trust to visit your base/stash



How it works:

* For each player, a chunk coordinate offset is generated

* Packets that contain coordinates are modified with that offset

* Respawns/server switches will regenerate the offset or disconnect the player

* Various exploits like bedrock patterns, eye of ender triangulation, and beehive data are blocked



It is highly recommended to use this in conjunction with the `actionLimiter` module



You should avoid allowing players to travel or respawn to 0,0, visit the worldborder, or any other known landmarks

to avoid leaking the offset.



There are multiple modes for how the offset is generated. Random is recommended as it reduces the likelihood

and impact of the offset being discovered.

**Usage**

  ```coordObf on/off```

  ```coordObf mode <random/constant/atLocation>```

  ```coordObf regenOnTpMinDistance <blocks>```

  ```coordObf randomMinDistanceFromSelf <blocks>```

  ```coordObf randomMinDistanceFromSpawn <blocks>```

  ```coordObf randomMaxDistanceFromSpawn <blocks>```

  ```coordObf constantOffset <x> <z>```

  ```coordObf constantOffsetNetherTranslate on/off```

  ```coordObf constantOffsetMinSpawnDistance <blocks>```

  ```coordObf atLocation <x> <z>```

  ```coordObf obfuscateBedrock on/off```

  ```coordObf obfuscateBiomes on/off```

  ```coordObf obfuscateBiomesKey <biomeId>```

  ```coordObf obfuscateLighting on/off```

  ```coordObf eyeOfEnderDisconnect on/off```

  ```coordObf blockOffsetsDisconnect on/off```

  ```coordObf validateSetup on/off```


### elytrapilot

Autopilot elytra flight. Deploys, steers, fires fireworks, and lands.

Needs an elytra worn + firework rockets in the hotbar. Short alias: .fly

**Aliases:** `fly`

**Usage**

  ```elytrapilot on/off```

  ```elytrapilot to <x> <z>            (fly to coords using the climb/glide profile, then land)```

  ```elytrapilot heading <degrees>     (free-fly a Minecraft yaw until stopped: 0 south, 90 west, 180 north, -90 east)```

  ```elytrapilot ceiling <y>           (top of the climb — ascend to here on fireworks)```

  ```elytrapilot floor <y>             (bottom of the glide — climb again when you sink to here)```

  ```elytrapilot glidepitch <deg>      (nose-down pitch while gliding; ~+2 = max distance)```

  ```elytrapilot climbpitch <deg>      (nose-up pitch while firework-climbing; ~42 = max height)```

  ```elytrapilot glideratio <r>        (blocks forward per block down when gliding; sets descent lead)```

  ```elytrapilot groundy <y>           (approx ground height at the target, for descent timing)```

  ```elytrapilot boostspeed <v>        (fire a firework when speed drops below v blocks/tick)```

  ```elytrapilot interval <ticks>      (max ticks between fireworks)```

  ```elytrapilot lookahead <blocks>    (terrain avoidance scan distance)```

  ```elytrapilot arrive <blocks>       (how close to the target counts as arrived)```

  ```elytrapilot maxflight <ticks>     (hard per-flight time cap before aborting; 20 ticks/s, 36000 = 30 min)```

  ```elytrapilot descend <blocks>      (distance from target to start descending)```

  ```elytrapilot takeoff <on/off>      (on = pulse-jump to deploy; off = assume airborne/ledge)```

  ```elytrapilot swap <on/off>         (auto-swap in a fresh elytra mid-flight when the worn one wears out)```

  ```elytrapilot swapdur <n>           (swap the worn elytra at this remaining durability; max is 432)```

  ```elytrapilot sparedur <n>          (min remaining durability for an inventory elytra to count as a spare)```

  ```elytrapilot clearance <blocks>    (min height above ground before a flight-dropping swap is attempted)```

  ```elytrapilot lastelytra dur <n>    (no spare left: worn elytra at this durability triggers the graceful emergency landing; 0-432, 0 = failsafe off)```

  ```elytrapilot lastelytra logout <on/off> (on the last-elytra emergency landing, also log out to preserve the bot + kit where it lands)```

  ```elytrapilot lastelytra            (show the last-elytra failsafe config)```

  ```elytrapilot grief                 (show the blockage-handling escalation ladder)```

  ```elytrapilot grief gaps <on/off>   (destroyed road surface but open band: power-fly across on fireworks)```

  ```elytrapilot grief walls <on/off>  (full-height blockage near spawn: reroute via the ring-road web)```

  ```elytrapilot grief detour <on/off> (full-height blockage far out: descend below the road, fly past, climb back — no side highway needed)```

  ```elytrapilot grief detourahead <n> (first detour's length along the road axis; each attempt doubles it)```

  ```elytrapilot grief detourattempts <n> (detour attempts before giving up on the nether route)```

  ```elytrapilot grief ringmax <blocks>(farther than this from a ring crossing, skip the web and detour locally)```

  ```elytrapilot grief overworld <on/off> (LAST RESORT: portal out, fly 8x the distance overworld, portal back past the blockage)```

  ```elytrapilot grief logout <on/off> (log out after giving up on a blockage; separate from lastelytra logout)```

  ```elytrapilot ebounce <on/off>      (bounce-highway mode: skip along a flat road, no fireworks)```

  ```elytrapilot road <y>              (the flat road's surface Y, for ebounce)```

  ```elytrapilot maxspeed <bps>        (speed cap in blocks/sec; 2b2t limit is 40 — keep ~38)```

  ```elytrapilot bouncepitch <deg>     (e-bounce flat-road skim pitch; ~0 matches a real capture)```

  ```elytrapilot bouncejump <on/off>   (e-bounce: allow the launch/recover jump; the bounce itself is a jumpless skip)```

  ```elytrapilot bouncejumpspeed <bps> (e-bounce: only jump to launch/recover below this speed; above it the skip carries it low)```

  ```elytrapilot bouncehop <on/off>    (e-bounce: proactively glide over terrain ahead; off = bounce through + walk-past real walls)```

  ```elytrapilot bouncestall <ticks>   (ticks of near-zero bounce speed before giving up to a walk-past)```

  ```elytrapilot redeploy <ticks>      (min ticks between START_FALL_FLYING re-sends during e-bounce)```

  ```elytrapilot bouncestyle <jumptoggle|legacy>  (e-bounce input style; jumptoggle deploys only on a fresh jump press)```

  ```elytrapilot bouncepitchmode <fixed|optimal>  (jumptoggle pitch: the fastest pitch for each tick of the hop (default), or a fixed angle)```

  ```elytrapilot bouncefixedpitch <deg>  (jumptoggle fixed pitch; default 72.4)```

  ```elytrapilot bounceedgedeploy <on/off>  (jumptoggle: re-deploy the same tick the server ends the glide)```

  ```elytrapilot bouncedebug <on/off>  (log per-tick bounce telemetry: y / speeds / pitch / fall-flying, for tuning)```

  ```elytrapilot bouncekick <firework|sprint>  (how the bounce reaches speed: firework boost, or RUN-to-start then ramp)```

  ```elytrapilot bouncekickpitch <deg> (firework-kickstart dive pitch; shallow so the boost goes horizontal)```

  ```elytrapilot bounceinject <bpt>    (HOLD maintenance cap: max horizontal speed added per tick; steady need ~0.02)```

  ```elytrapilot bouncerunspeed <bps>  (sprint-start: ground speed to reach by running before deploying)```

  ```elytrapilot bouncerunramp <bps>   (sprint-start: how fast injected speed ramps up from the running start)```

  ```elytrapilot highway <dir>         (follow a 2b2t nether highway from 0,0: N/S/E/W/NE/SE/NW/SW; sets ebounce + y120)```

  ```elytrapilot pass <on/off>         (on obstacle: settle + Baritone past it along the axis, then resume bounce)```

  ```elytrapilot passahead <blocks>    (how far along the axis to aim the Baritone bypass)```

  ```elytrapilot reroute <on/off>      (terrain-aware approach: re-route around terrain to a safe landing)```

  ```elytrapilot rerouteangle <deg>    (max heading deviation the re-route may use; up to ~70)```

  ```elytrapilot pathclearance <n>     (vertical clearance the glide path keeps above terrain)```

  ```elytrapilot landsearch <blocks>   (radius to search around the target for a clear landing spot)```

  ```elytrapilot baritoneland <on/off> (walk the last leg with Baritone if covered/indoors/underground)```

  ```elytrapilot climbmargin <n>       (stop boosting this many blocks below the ceiling; saves fireworks)```

  ```elytrapilot landcut <n>           (cut the glide + drop in within this many blocks of the ground)```

  ```elytrapilot divefloor <y>         (over target: dive hard above this Y to shed excess altitude, land gently below)```

  ```elytrapilot divepitch <deg>       (nose-down pitch for the aggressive over-target spiral dive)```

  ```elytrapilot cruisescale <on/off>  (overworld/End: distance-scale the cruise ceiling — climb ONCE to the height the leg needs, then glide all the way in)```

  ```elytrapilot cruiseglide <r>       (glide ratio at the managed speed band; sizes the climb, descent lead, undershoot re-climb, and firework estimate)```

  ```elytrapilot cruiseceil <y>        (hard cap on the distance-scaled cruise altitude; total rockets are cap-independent)```

  ```elytrapilot cruisespeed <min> <max> <hard>  (overworld/End glide speed band b/s: hold min-max, never overspeed/thrust past hard)```

  ```elytrapilot cruisetrim <deg>      (pitch nudge ± off glidepitch used to hold the speed band)```

  ```elytrapilot cruisebrake <deg>     (nose-up pitch to brake when the glide overspeeds past the hard cap)```

  ```elytrapilot cruiseband <n>        (legacy sawtooth amplitude — unused by the single climb+glide profile)```

  ```elytrapilot climbfire <ticks>     (patient climb cadence — one rocket then coast; ~120 = 6s, matches efficient manual flight)```

  ```elytrapilot altperrocket <n>      (blocks of altitude per flight-3 rocket at climbpitch; feeds the firework estimate)```

  ```elytrapilot estimatefw <on/off>   (size the pre-flight firework requirement to the overworld-direct trip distance)```

  ```elytrapilot fwmargin <m>          (safety multiplier on the estimated rocket count)```

  ```elytrapilot trip <x> <z> [y]      (plan a journey to OVERWORLD coords: direct if within ~100k of spawn, else via the nether)```

  ```elytrapilot trip nether <x> <z>   (destination IS in the nether: enter a portal, fly to the exact coords, land there)```

  ```elytrapilot trip highways <on/off>(nether transit leg: e-bounce a highway vs fly open-nether straight to the target)```

  ```elytrapilot trip radius <blocks>  (overworld-direct cutoff: targets within this distance OF THE BOT fly direct, beyond it route via the nether)```

  ```elytrapilot trip acquire <blocks> (within this perpendicular distance of the chosen highway, Baritone walks onto the road instead of nether-flying)```

  ```elytrapilot trip route new <name> ow <x> <y> <z> | nether   (create a saved multi-leg route; ends overworld at x,y,z or in the nether)```

  ```elytrapilot trip route leg <name> <ride|fly> coord <nx> <nz> [roadY]   (append a leg to a nether endpoint; ride=e-bounce a road, fly=open-nether)```

  ```elytrapilot trip route leg <name> <ride|fly> head <dir> <dist> [roadY] (append a leg by heading+distance from the last waypoint)```

  ```elytrapilot trip route run|show|del|dellast <name> / trip route list   (run / inspect / manage saved routes)```

  ```elytrapilot stop                  (end the flight and cancel the trip)```

  ```elytrapilot trip off              (cancel/reset an in-progress trip)```

  ```elytrapilot trip startonconnect <on/off> (armed trip starts/resumes when the bot enters the world)```

  ```elytrapilot panel                 (post an interactive trip panel to Discord: dimension dropdown + typed X/Y/Z modal + launch)```

  ```elytrapilot netherceiling <y>     (hard altitude cap in the nether; never climb above it / into bedrock)```

  ```elytrapilot nethercruise <y>      (preferred open-nether flight altitude; holds ~this Y and dodges in 3D)```

  ```elytrapilot native <on/off>       (native nether-pathfinder: full-route planning through UNLOADED chunks via seed terrain-gen)```

  ```elytrapilot seed <long>           (world seed for native nether routing; default = 2b2t's nether seed)```

  ```elytrapilot netherfrontier <slow> <hold>  (highway e-bounce: blocks of loaded terrain ahead below which to coast / brake)```

  ```elytrapilot hoppitch <deg>        (climb angle when gliding over an on-road obstacle)```

  ```elytrapilot solver <on/off>       (simulation flight solver: fly only pitches whose simulated future is collision-free)```

  ```elytrapilot simticks <n>          (ticks of elytra physics simulated per candidate pitch; Baritone uses 20)```

  ```elytrapilot pitchrange <deg>      (pitch sweep around the direct line, ± degrees; Baritone uses 25)```

  ```elytrapilot boostbelow <bps>      (solver path: fire a rocket when speed drops below this and not already boosted)```

  ```elytrapilot setbackhold <ticks>   (after a server position setback, hold all rockets this long; never fight a rubberband)```

  ```elytrapilot relaunchpitch <deg>   (relaunch pitch when a CEILING is above: shallow ~-20 = slide forward out from under it)```

  ```elytrapilot relaunchpitchup <deg> (relaunch pitch when OPEN SKY is above: steep ~-75 = punch straight up out of a lava ocean)```

  ```elytrapilot pitstop at <x> <z>    (program an INTERMEDIATE stop coordinate, in the bot's current dimension)```

  ```elytrapilot pitstop logout <on/off>   (on reaching the pitstop, land + log out; relogin after the timer)```

  ```elytrapilot pitstop setspawn <on/off> (at the pitstop, set a bed (overworld) / glowstone-charged respawn anchor (nether))```

  ```elytrapilot pitstop nether <on/off>   (the pitstop coordinate is a NETHER coordinate)```

  ```elytrapilot pitstop radius <blocks>   (how close to the pitstop counts as reached)```

  ```elytrapilot pitstop timer <minutes>   (minutes logged out before relogging in; `pitstop timer off` = stay out)```

  ```elytrapilot pitstop relogonfail <on/off> (off = a FAILED spawn-set keeps the bot logged out, ignoring the timer)```

  ```elytrapilot pitstop off / pitstop     (disarm / show the pitstop + goal stop config)```

  ```elytrapilot goal logout <on/off>      (log out on reaching the ULTIMATE destination; relogin after the goal timer)```

  ```elytrapilot goal setspawn <on/off>    (set a bed/respawn-anchor spawn point at the destination)```

  ```elytrapilot goal timer <minutes> | off   (relogin delay at the destination; off/0 = stay parked, logged out)```

  ```elytrapilot goal relogonfail <on/off> (off = a FAILED spawn-set keeps the bot logged out at the destination)```


### extraChat

Extra chat features and modifications.

**Usage**

  ```extraChat on/off```

  ```extraChat hideChat on/off```

  ```extraChat hideWhispers on/off```

  ```extraChat hideDeathMessages on/off```

  ```extraChat showConnectionMessages on/off```

  ```extraChat insertClickableLinks on/off```

  ```extraChat hide2b2tActionBarText on/off```

  ```extraChat whisperCommand <command>```

  ```extraChat replace2b2tChatCommands on/off```

  ```extraChat prefix on/off```

  ```extraChat prefix set <prefix>```

  ```extraChat suffix on/off```

  ```extraChat suffix set <suffix>```

  ```extraChat suffix random on/off```


### ignore

Hides chat and death messages and notifications from a configured list of players.

**Usage**

  ```ignore add/del <player>```

  ```ignore addAll <player 1>,<player 2>...```

  ```ignore list```

  ```ignore clear```


### killAura

Attacks entities near the player.



Custom target names: https://github.com/aquariusnetwork9/AquariusProxy/wiki/Entity-Names



Aggressive mobs are mobs that are actively targeting and attacking the player.

**Aliases:** `ka`

**Usage**

  ```killAura on/off```

  ```killAura attackDelay <ticks>```

  ```killAura tpsSync on/off```

  ```killAura targetPlayers on/off```

  ```killAura targetHostileMobs on/off```

  ```killAura targetNeutralMobs on/off```

  ```killAura targetNeutralMobs onlyAggressive on/off```

  ```killAura targetCustom on/off```

  ```killAura targetCustom add/del <entityType>```

  ```killAura ignoreNamedMobs on/off```

  ```killAura weaponSwitch on/off```

  ```killAura weaponType <any/sword/axe>```

  ```killAura weaponMaterial <any/diamond/netherite>```

  ```killAura raycast on/off```

  ```killAura priority <none/nearest>```


### autobow

Ranged combat: draw+fire a bow / charge+fire a crossbow at hostiles in a distance band. Gravity-compensated

aim with target leading and line-of-sight gating. Leaves point-blank targets to KillAura's melee.

**Aliases:** `bow`

**Usage**

  ```autobow on/off```

  ```autobow range <min> <max>        (engage band in blocks; default 4..32)```

  ```autobow draw <ticks>             (bow full-draw ticks; default 20)```

  ```autobow crossbowcharge <ticks>   (crossbow charge ticks; default 25)```

  ```autobow tpssync <on/off>         (scale charge by server TPS; default on)```

  ```autobow lead <on/off>            (lead moving targets; default on)```

  ```autobow los <on/off>             (require line-of-sight to fire; default on)```

  ```autobow aimheight <0..1>         (aim point up the target's body; default 0.6)```

  ```autobow hostiles <on/off>        (fire at hostile mobs; default on)```

  ```autobow players <on/off>         (fire at players; default off)```

  ```autobow prefercrossbow <on/off>  (prefer crossbow over bow; default off)```

  ```autobow cooldown <ticks>         (wait between shots; default 10)```

  ```autobow mobile <on/off>          (strafe/kite while aiming instead of standing still; default on)```

  ```autobow dodge <on/off>           (sidestep incoming arrows; default on)```


### modulePriority

Configures the priority of AquariusProxy modules.



A higher priority means the module's actions (like rotations, clicks, etc.) will take precedence over modules with lower priorities.



Should not be edited normally, only for advanced use cases.



Default module priorities may be changed between versions.

**Usage**

  ```modulePriority autoTotem <default/int>```

  ```modulePriority autoArmor <default/int>```

  ```modulePriority autoEat <default/int>```

  ```modulePriority autoOmen <default/int>```

  ```modulePriority click <default/int>```

  ```modulePriority killAura <default/int>```

  ```modulePriority pathfinder <default/int>```

  ```modulePriority spawnPatrol <default/int>```

  ```modulePriority antiAfk <default/int>```

  ```modulePriority autoMend <default/int>```

  ```modulePriority autoDrop <default/int>```

  ```modulePriority autoFish <default/int>```

  ```modulePriority spook <default/int>```

  ```modulePriority list```


### multi

Execute multiple commands one after another



Each command is separated by a double comma: `,,`



The contained commands do not have a prefix.



Example: `multi friend add rfresh2,,say hello,,pearlLoader load rfresh2`

**Aliases:** `x`

**Usage**

  ```multi <command1>,,<command2>...```


### pathfinder

Baritone pathfinder. Routes the bot to goals on foot, and can ride bubble columns

(soul-sand up / magma down) as first-class moves when one lies on the path.

**Aliases:** `path` / `b`

**Usage**

  ```pathfinder goto <x> <z>```

  ```pathfinder goto <x> <y> <z>```

  ```pathfinder goto <waypointId>```

  ```pathfinder walk <x> <z>  (never breaks or places blocks)```

  ```pathfinder walk <x> <y> <z>```

  ```pathfinder walk outside```

  ```pathfinder elytra <x> <z>```

  ```pathfinder elytra <x> <y> <z>```

  ```pathfinder stop```

  ```pathfinder follow```

  ```pathfinder follow <playerName>```

  ```pathfinder thisway <blocks>```

  ```pathfinder getTo <block>```

  ```pathfinder mine <block>```

  ```pathfinder click <left/right> <x> <y> <z>```

  ```pathfinder click <left/right> <waypointId>```

  ```pathfinder click <left/right> entity <type/id>```

  ```pathfinder break <x> <y> <z>```

  ```pathfinder place <x> <y> <z> <item>```

  ```pathfinder near <x> <y> <z> <rangeSq>```

  ```pathfinder pickup```

  ```pathfinder pickup <item>```

  ```pathfinder clearArea <pos1> <pos2>```

  ```pathfinder status```

  ```pathfinder settings```

  ```pathfinder bubbledebug <x> <y> <z>  (dump the pathfinder's per-block view of a bubble-column shaft)```


### pearlLoader

Loads player's pearls.



Positions must be of interactable blocks like levers, buttons, trapdoors, etc.



They should be unobstructed and reachable.

**Aliases:** `pl`

**Usage**

  ```pearlLoader add <id> <x> <y> <z>```

  ```pearlLoader del <id>```

  ```pearlLoader clear```

  ```pearlLoader load <id>```

  ```pearlLoader list```

  ```pearlLoader returnToStartPos on/off```

  ```pearlLoader doubleClick on/off```


### pearldrop

Deposit ender pearls into pearl stasis chambers (a water/bubble column with soul sand at the

bottom and a trapdoor on top). The bot walks to the rim, sneak-overhangs the column, aims at the

soul-sand centre, throws a pearl in, and backs off. Needs ender pearls in its inventory.

**Aliases:** `pd`

**Usage**

  ```pearldrop on/off```

  ```pearldrop scan [radius]          (find chambers in loaded chunks; lists them with indices)```

  ```pearldrop list                   (reprint the last scan)```

  ```pearldrop drop <x> <y> <z> [n]   (deposit into the chamber near these coords; auto-picks an empty one)```

  ```pearldrop pick <indices>         (deposit into scanned chambers by index, e.g. 'pick 1 3 4')```

  ```pearldrop all                    (deposit into every empty chamber from the last scan)```

  ```pearldrop count <n>              (pearls to deposit per chamber)```

  ```pearldrop stop                   (cancel the current run)```

  ```pearldrop depth <n>              (min water depth to count as a chamber)```

  ```pearldrop radius <n>             (scan horizontal radius)```

  ```pearldrop yrange <n>             (scan vertical half-range around the bot)```

  ```pearldrop tolerance <n>          (search radius for 'drop <coords>')```

  ```pearldrop spacing <ticks>        (ticks between throws into one chamber)```

  ```pearldrop eyeheight <d>          (eye height used to aim; ~1.27 sneaking)```

  ```pearldrop priority <n>           (input priority for the sneak/aim/throw control)```

  ```pearldrop closetrapdoor <on/off> (shut an open trapdoor before depositing)```

  ```pearldrop panel                  (post an interactive pearl-drop panel to Discord: scan/drop buttons + drop/settings modals)```


### pearlplus

Allow players to load pearls without whitelist through whispers.

**Aliases:** `pp`

**Usage**

  ```pearlplus <on/off>```

  ```pearlplus list```

  ```pearlplus list clear```

  ```pearlplus add <playerName> <pearlId> <x> <y> <z>```

  ```pearlplus del <playerName> <pearlId>```

  ```pearlplus defaultpearlid <word|none>```

  ```pearlplus load <playerName> <pearlId>```

  ```pearlplus returnpos <on/off>```

  ```pearlplus strict <on/off>```

  ```pearlplus loadcommand <word>```

  ```pearlplus autodetect <on/off>```

  ```pearlplus autodetect temp <on/off>```

  ```pearlplus distancecheck <on/off>```

  ```pearlplus autodefault <on/off>```

  ```pearlplus whitelist <on/off / add / clear / list / remove>```

  ```pearlplus droppearlafterload <on/off>```

  ```pearlplus set-restock-container <x> <y> <z>```

  ```pearlplus set-restock-container clear```

  ```pearlplus debug <true/false>```


### pearlpull

Pull YOUR OWN stored pearl (PearlPlus). Gated by the `pearl.pull` permission.



Resolves the caller's identity automatically, so a member with a token can pull over the HTTP API

(or in-game) without naming themselves. Admins use `pearlplus load <name> <id>` to pull anyone's.

**Usage**

  ```pearlpull```

  ```pearlpull <pearlId>```


### ppApi

Manages the PearlPlus web API used by the PearlPlus client mod.

Per-user tokens only work for that player's own pearls. A new token is shown once,

in this reply (so the admin Discord log keeps it) and in the console log.

**Usage**

  ```ppApi on/off```

  ```ppApi port <port>```

  ```ppApi bindHost <host>```

  ```ppApi auth <token>```

  ```ppApi auth regenerate```

  ```ppApi masterToken on/off```

  ```ppApi selfService on/off```

  ```ppApi selfService cooldown <minutes>```

  ```ppApi user add <playerName>```

  ```ppApi user reset <playerName>```

  ```ppApi user remove <playerName>```

  ```ppApi user list```

  ```ppApi rateLimiter on/off```

  ```ppApi rateLimiter requestsPerMinute <requestCount>```


### bridge

Bidirectional link to the ProxyBridge client mod (a Meteor addon, MC 1.21.4) over the

proxybridge:main plugin channel. Pushes live waypoints (e.g. PearlDrop's empty stasis chambers)

for the mod to render, and routes allow-listed commands the mod sends back.

**Aliases:** `proxybridge` / `wpbridge`

**Usage**

  ```bridge on/off```

  ```bridge status                  (connected mods, published groups, settings)```

  ```bridge test                    (push a debug waypoint at the bot to verify rendering)```

  ```bridge test clear              (remove the debug waypoint)```

  ```bridge pearldrop <on/off>      (auto-publish PearlDrop empties as waypoints)```

  ```bridge spectators <on/off>     (also send to spectators, not just the controlling player)```

  ```bridge strip <on/off>          (hide proxybridge:main from the real server)```

  ```bridge interval <ticks>        (min ticks between waypoint publishes)```

  ```bridge allow list              (show the cmd/invoke allow-list)```

  ```bridge allow add <command>     (allow the mod to invoke a command)```

  ```bridge allow remove <command>  (disallow a command)```


### litematica

Auto-build a structure from a .litematic, .schem (WorldEdit), old .schematic (MCEdit) or vanilla .nbt schematic, layer by layer from one

corner, in the exact block states (stairs, slabs, logs, doors, ...). Blocks are airplaced; out-of-reach

parts are reached by walking on the build and pillaring / bridging with the scaffold block, which is

removed at the end. Out of a material with no stock: pauses and alerts (or keeps going, see `missing`).

**Aliases:** `lite` / `schematic`

**Usage**

  ```litematica on/off```

  ```litematica load <file>             (parse a schematic from the schematics dir)```

  ```litematica list                    (list available schematic files)```

  ```litematica origin <x> <y> <z>      (where the schematic's min corner is built)```

  ```litematica origin here             (use the bot's current position)```

  ```litematica start                   (begin building)```

  ```litematica pause                   (soft-pause; resume with start)```

  ```litematica skip <n>                (paused for materials: skip the next n missing blocks and keep going)```

  ```litematica skip all                (skip every missing block and keep going)```

  ```litematica missing <pause/continue> (what to do when a material runs out)```

  ```litematica scaffold <item>         (block used to climb; removed at the end)```

  ```litematica reach <blocks>          (max place distance, default 4.5)```

  ```litematica settle <ticks>          (wait after each place before checking it, default 8; lower on low ping)```

  ```litematica fast <on/off>           (pipelined plain blocks: several a tick, no turn/settle each; 2b2t-safe budget)```

  ```litematica fast burst <n>          (places sent at once after a pause, default 4)```

  ```litematica elytra <on/off>         (fly with elytra + rockets to high / far spots instead of pillaring)```

  ```litematica elytra rise <n> | distance <n> | swapback <on/off> (when to fly; chestplate back after)```

  ```litematica probe reach <item>      (place at rising distances: what reach the server accepts)```

  ```litematica probe rate <ticks> <item> [jump] (a wall, one place every n ticks: how fast it accepts)```

  ```litematica probe rot <degrees> <item> (place looking beside the block: rotation check)```

  ```litematica probe face <item>       (click the face pointing away: position check)```

  ```litematica probe multi <perTick> <item> (several places in one tick, one look: how many per tick it takes)```

  ```litematica probe status|stop```

  ```litematica stop                    (stop and disarm)```

  ```litematica status                  (schematic, progress, missing materials)```

  ```litematica restock chests <on/off>```

  ```litematica restock shulkers <on/off>```

  ```litematica restock radius <blocks>```

  ```litematica storage <x1 y1 z1 x2 y2 z2> | storage clear (only use chests in this area)```

  ```litematica empties <x y z> | empties clear (where empty shulkers go)```

  ```litematica carry <n>               (shulkers carried per trip, 0 = as many as fit)```

  ```litematica kit <on/off>            (only a little needed from a shulker: open it at the storage, take that, put it back)```

  ```litematica handback <on/off>       (each trip: put back carried shulkers it needs less than half of, after taking its share)```

  ```litematica craft <on/off>          (craft what runs out from what it carries: planks from logs, stairs, doors...)```

  ```litematica echest <on/off> | echest shulkers <n> (extra shulkers kept in its ender chest; needs silk touch)```

  ```litematica check                   (material check: what is left to build against storage and what the fleet holds)```

  ```litematica convert <file> --to=<litematic|nbt|schem>  (write the schematic in another format)```

  ```litematica split <file> [--blocks=N] [--size=N] [--terrain] [--exclude=a,b] [--area=x0,z0,x1,z1] [--out=folder]```

  ```litematica                         (cut a huge schematic into parts in <name>-parts/)```

  ```litematica series <folder>         (build a split schematic part by part; several bots can share one)```

  ```litematica series status / off / reset / materials```

  ```litematica fleet name <name>       (name this bot claims series parts under)```

  ```litematica folder <path|default>   (schematics folder; share one between fleet bots)```

  ```litematica tools                   (split / convert progress)```

  ```litematica panel                   (open the Discord control panel)```


### highway

Nether highway builder: digs a tunnel and paves an obsidian floor with guardrails along any of the 8 directions, starting one block

ahead of the bot. Seals lava it uncovers, mines ender chests for obsidian when low, unpacks carried

shulkers and pulls shulkers from its ender chest. Stand on the highway line facing the build direction.

**Aliases:** `hwy` / `highwaybuilder`

**Usage**

  ```highway on/off```

  ```highway start [direction]       (begin from here; uses the set direction if omitted)```

  ```highway pause                   (soft-pause)```

  ```highway resume```

  ```highway echest <on/off>         (mine ender chests for obsidian when low)```

  ```highway lava <on/off>           (seal lava the dig exposes)```

  ```highway lavarange <0-4>         (also fill lava sources this far past the walls, default 2)```

  ```highway stop                    (stop and disarm)```

  ```highway status```

  ```highway dir <n/s/e/w/ne/nw/se/sw>```

  ```highway width <blocks>          (floor width, default 5)```

  ```highway rails <on/off>          (obsidian guardrails one block up on both sides, default on)```

  ```highway railclear <on/off>      (also dig out the space above the guardrails)```

  ```highway height <blocks>         (air clearance above the road)```

  ```highway distance <blocks>       (0 = until stopped / world border)```

  ```highway block <item>            (building block, default obsidian)```

  ```highway floor <on/off>```

  ```highway restock chests <on/off>```

  ```highway restock shulkers <on/off>```

  ```highway restock radius <blocks>```


### rateLimiter

Limits how often players are allowed to attempt logins and send packets.



The rate limit is counted as the number of seconds between logins allowed.

The login rate limit is per IP address.



The packet rate limiter is counted per connection.

Packets received are counted in a configurable interval of seconds.

If more packets than the rateLimit are received in that interval, the player is disconnected.

**Usage**

  ```rateLimiter login on/off```

  ```rateLimiter login rateLimit <seconds>```

  ```rateLimiter packet on/off```

  ```rateLimiter packet interval <seconds>```

  ```rateLimiter packet rateLimit <int>```


### replay

Captures a ReplayMod recording.



Replays can optionally be uploaded to discord if they are under the discord message size limit.



If a replay is too large for discord, it can be uploaded to https://file.io instead if `fileIoUpload` is enabled.



A `maxRecordingTime` of 0 means there is no limit, however, recording are always stopped on disconnects.



`autoRecord mode <mode` can automatically record while certain conditions are met.



Additional recording modes can be configured in the `visualRange` command.

**Usage**

  ```replay start```

  ```replay stop```

  ```replay discordUpload on/off```

  ```replay fileIoUpload on/off```

  ```replay maxRecordingTime <minutes>```

  ```replay autoRecord mode <off/online/proxyConnected/playerConnected/health>```

  ```replay autoRecord health <integer>```

  ```replay featureFlags on/off```


### requeue

Cancels KeepAlive packets until the client is kicked to 2b2t's queue.



This should kick you to the start of the queue, similar to a reconnect queue skip.



Can be useful for resetting player state without having to do a full reconnect

**Usage**

  ```requeue```


### respawn

Performs a respawn

**Usage**

  ```respawn```


### rotate

Rotates the bot in-game.



Note that many other modules can change the player's rotation after this command is executed.

**Usage**

  ```rotate```

  ```rotate <yaw> <pitch>```

  ```rotate yaw <yaw>```

  ```rotate pitch <pitch>```


### sendMessage

Sends a message in-game.

**Aliases:** `say` / `m`

**Usage**

  ```sendMessage <message>```


### switch

Switch the connected player to an alternate MC server.



Can be used to switch between multiple AquariusProxy instances quickly.



Servers being switched to must have transfers enabled and be on an MC version >=1.20.6

**Usage**

  ```switch```

  ```switch register <name> <address> <port>```

  ```switch del <name>```

  ```switch clear```

  ```switch list```

  ```switch <name>```


### sessionTimeLimit

Sends an in-game warning before you are kicked for reaching the 2b2t session time limit.

**Usage**

  ```sessionTimeLimit on/off```

  ```sessionTimeLimit refresh```

  ```sessionTimeLimit ingame list```

  ```sessionTimeLimit ingame add <minutes>```

  ```sessionTimeLimit ingame del <minutes>```

  ```sessionTimeLimit ingame clear```

  ```sessionTimeLimit discord list```

  ```sessionTimeLimit discord add <minutes>```

  ```sessionTimeLimit discord add <minutes> mention```

  ```sessionTimeLimit discord del <minutes>```

  ```sessionTimeLimit discord clear```


### skin

Temporarily change your skin to another player's skin.



This is only client-side and only affects how you see yourself.

**Usage**

  ```skin <playerName>```


### spammer

Spams messages or whispers in-game. Use with caution, this can and will get you muted.



To add messages in bulk, use the `addAll` subcommand. Each message is delimited by the `,,` characters.

**Aliases:** `spam`

**Usage**

  ```spammer on/off```

  ```spammer whisper on/off```

  ```spammer whilePlayerConnected on/off```

  ```spammer delayTicks <int>```

  ```spammer randomOrder on/off```

  ```spammer appendRandom on/off```

  ```spammer list```

  ```spammer clear```

  ```spammer add <message>```

  ```spammer addAt <index> <message>```

  ```spammer addAll <message 1>,,<message 2>...```

  ```spammer del <index>```


### spawnPatrol

Patrols spawn and paths to any player it finds, killing them if you have kill aura enabled.

**Usage**

  ```spawnPatrol on/off```

  ```spawnPatrol goal <x> <y> <z>```

  ```spawnPatrol maxPatrolRange <blocks>```

  ```spawnPatrol targetOnlyNakeds on/off```

  ```spawnPatrol targetOnlyBedrock on/off```

  ```spawnPatrol stickyTargeting on/off```

  ```spawnPatrol targetAttackers on/off```

  ```spawnPatrol nether on/off```

  ```spawnPatrol stuckKill on/off```

  ```spawnPatrol stuckKill seconds <seconds>```

  ```spawnPatrol stuckKill minDist <blocks>```

  ```spawnPatrol stuckKill antiStuck on/off```

  ```spawnPatrol ignore add/del <player>```

  ```spawnPatrol ignore addAll <player1,player2,...>```

  ```spawnPatrol ignore clear```

  ```spawnPatrol ignore list```


### whispercontrol

Let authorized players whisper the bot commands: protect, come, goto, patrol, mine, stop.

Authorization is RBAC when enabled (module.whispercontrol + the verb's perm), else owner-only.

**Aliases:** `wc`

**Usage**

  ```whispercontrol on/off```

  ```whispercontrol followradius <blocks>          (`protect` leash + hostile-scan radius; default 32)```

  ```whispercontrol engageradius <blocks>          (`protect` how close it chases a mob — ≤ melee reach; default 2)```

  ```whispercontrol wander <on/off>                (`protect` roams the perimeter when no mob is near; default on)```

  ```whispercontrol wanderradius <blocks>          (`protect` how far it roams while wandering; default 12)```

  ```whispercontrol comethreshold <blocks>         (`come`/`goto` walk within this, fly beyond it; default 200)```

  ```whispercontrol killaura <on/off>              (`protect` also turns on KillAura)```

  ```whispercontrol bow <on/off>                   (`protect` also turns on AutoBow — shoots ranged threats, stays mobile)```

  ```whispercontrol chestplateswap <on/off>        (`protect` trades a worn elytra for a chestplate in combat range)```

  ```whispercontrol goto <x> <y> <z>               (send the bot to coords; used by the mod's off-chat /pb goto)```

  ```whispercontrol whisper <verb> [args]          (dispatch any verb via HTTP, bypassing 2b2t's chat spam filter)```

  ```whispercontrol patrol <x> <y> <z> <range>     (set the `patrol` preset area)```

  ```whispercontrol mine <x1> <z1> <x2> <z2> <minY> <maxY>  (set the `mine` preset box)```

  ```whispercontrol panel                          (post the interactive control panel to Discord)```


### swap

Swaps the current controlling player to spectator mode.

**Usage**

  ```swap```

  ```swap force```


### spook

Rotates and stares at players in visual range.



Can often confuse other players in-game into thinking you are a real player.

**Usage**

  ```spook on/off```

  ```spook mode <visualRange/nearest>```


### stalk

Sends alerts when players join or leave

**Usage**

  ```stalk on/off```

  ```stalk list```

  ```stalk add/del <player>```


### tasks

Schedules commands to be executed after a delay or after specified events.



Examples:

`tasks add timed loadMyPearl 15m pearlLoader load rfresh`

`tasks add interval mapgen 30s 1h map generate`

`tasks add daily morning 08:00 say good morning`

`tasks add event continueTraveling online once b goto 0 1500`

**Aliases:** `task`

**Usage**

  ```tasks add timed <id> <delay> <command>```

  ```tasks add interval <id> <startDelay> <repeatDelay> <command>```

  ```tasks add daily <id> <time> <command>```

  ```tasks add event <id> <connect/death/disconnect/online/playerConnect/playerDisconnect> <repeat/once> <command>```

  ```tasks del <id>```

  ```tasks list```

  ```tasks clear```

  ```tasks logCommandActionOutput on/off```

  ```tasks taskCommandExecutedNotification on/off```


### routine

Runs commands one after the other. Each step starts when the job of the last one is done:

crafting, enchanting, kits, trading, mining, building, trips and the others in `jobs`.



Example:

`routine add supplies travel to storage`

`routine add supplies autocraft on`

`routine add supplies kitmaker on`

`routine start supplies`



A step can be any command, `wait 10m`, or commands that belong together, separated by two commas as in `multi`:

`routine add supplies autocraft clear,,autocraft add torch 64,,autocraft on`

Jobs use the settings they have at that moment.



`limit` -> switch the job off after this time and go on

`onfail next` -> go on when the step stops early. Otherwise the routine stops there

`repeat` -> number of rounds, `pause` -> time between them



It goes on where it was after a disconnect or a restart. To start it every day:

`tasks add daily supplies 08:00 routine start supplies`

**Aliases:** `routines`

**Usage**

  ```routine add <name> <command>```

  ```routine insert <name> <step> <command>```

  ```routine set <name> <step> <command>```

  ```routine remove <name> <step>```

  ```routine move <name> <step> <to>```

  ```routine limit <name> <step> <time/off>```

  ```routine onfail <name> <step> stop/next```

  ```routine repeat <name> <rounds/forever>```

  ```routine pause <name> <time/off>```

  ```routine start <name>```

  ```routine start <name> <step>```

  ```routine stop```

  ```routine skip```

  ```routine list```

  ```routine show <name>```

  ```routine rename <name> <newName>```

  ```routine del <name>```


### tickRate

Modifies the client tick rate, as a multiple of the default rate (20 ticks per second)



Example:



* 1.0 would be 20 tps

* 0.5 would slow down the tickrate to 10 tps

* 2.0 would speed up the tickrate to 40 tps

**Usage**

  ```tickRate <rate>```


### via

Configure the integrated ViaVersion module.



`zenithToServer` -> AquariusProxy connecting to the MC server

`playerToAquarius` -> players connecting to AquariusProxy

**Usage**

  ```via zenithToServer on/off```

  ```via zenithToServer disableOn2b2t on/off```

  ```via zenithToServer version auto```

  ```via zenithToServer version <MC version>```

  ```via playerToAquarius on/off```


### trader

Automatically restocks, trades with villagers, and stores the bought items.



Multiple trades can be configured, each for different villager professions and items.



See `set help` for additional commands that modify trade settings, like enchantments, post trade storage modes, and restock amounts.



`signs` -> label chests with enchantment signs ("Mending", "Feather Falling 4", "Blast Prot 4") and the

trader puts each book in the chest its sign is on. No level on the sign means the highest level.



`waitForInteractTimeout` -> timeout for server interactions like opening villager trade window

**Usage**

  ```trader on/off```

  ```trader add <id> <profession> <inputItem1> <outputItem> <inputItem1ChestPos> <outputChestPos>```

  ```trader add <id> <profession> <inputItem1> <inputItem2> <outputItem> <inputItem1ChestPos> <inputItem2ChestPos> <outputChestPos>```

  ```trader del <id>```

  ```trader clear```

  ```trader list```

  ```trader set help```

  ```trader set <id> group <groupId|none>  (share a group's supply profile; none = ungroup)```

  ```trader set <id> cycleCooldown <0-1200s>  (wait after this trade's sweep so its villagers restock; inherited from the group if grouped)```

  ```trader set <id> priceControl on/off  (on by default: buy only at the normal price, and only as many as keep it there; off = buy everything on offer)```

  ```trader group add <id>  /  group del <id>  /  group list```

  ```trader group <id> <field> <value>  (shared supply: chests, restock, carry caps, postTradeStore, overflowChest, minEmeralds, cycleCooldown, on/off)```

  ```trader signs  (list the enchantment signs on chests around the bot, nothing is changed)```

  ```trader signs apply [row]  (use each sign's chest as the output for that book; adds the trades that are missing)```

  ```trader targeting on/off  (only revisit villagers known to offer a configured trade; skip useless ones)```

  ```trader rescan  (forget learned villager offers and re-learn the hall)```

  ```trader villagers  (how many villagers are known / skipped)```

  ```trader cycleCooldown <seconds>  (0-1200; idle this long after a full sweep so villagers can restock; 0 = no wait)```

  ```trader waitForInteractTimeout <ticks>```

  ```trader logTradeStatusToDiscord on/off```

  ```trader panel  (post an interactive trader panel to Discord: toggle trades + timeout modal + run)```

  ```trader price status [id]  (what each villager asks now, its normal price, and how many can be bought without raising it)```


### visualRange

Configure the VisualRange notification feature.



Alerts are sent both in the terminal and in discord, with optional discord mentions.



`replayRecording` settings will start recording when players enter your visual range and stop

when players leave, after the set cooldown.



`enemy` mode will only record players who are not on your friends list.

`all` mode will record all players, regardless of being on the friends list.



To add players to the friends list see the `friends` command.

**Aliases:** `vr`

**Usage**

  ```visualRange on/off```

  ```visualRange list```

  ```visualRange enter on/off```

  ```visualRange enter mention on/off```

  ```visualRange enter whisper on/off```

  ```visualRange enter whisper message <message>```

  ```visualRange enter whisper cooldown <seconds>```

  ```visualRange enter whisper command <command>```

  ```visualRange enter whisper whilePlayerConnected on/off```

  ```visualRange leave on/off```

  ```visualRange logout on/off```

  ```visualRange ignoreFriends on/off```

  ```visualRange replayRecording on/off```

  ```visualRange replayRecording mode <enemy/all>```

  ```visualRange replayRecording cooldown <minutes>```


### travel

Gets the bot to a place without breaking a block. It walks if there is an open way,

otherwise it walks outside, flies, lands where it can walk in, and walks the rest.



Places are waypoints: `waypoints add <place> <x> <y> <z>`.

A place can have its own landing spot, which needs open sky above it.

**Usage**

  ```travel to <x> <z>```

  ```travel to <x> <y> <z>```

  ```travel to <place>```

  ```travel landing <place> <x> <y> <z>```

  ```travel landing <place> clear```

  ```travel stop```



