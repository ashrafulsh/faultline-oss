# Changelog

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/). Versions follow [Semantic Versioning](https://semver.org/).

## Unreleased

### Added

- A syslog line sent over UDP is published to Kafka, stored in Postgres and shown on a page that refreshes itself.
- Scripts that start and stop the stack, make local passwords, and refuse to start on a machine that is too small or whose ports are taken.
- Build with architecture rules, a coverage floor, a format check and guards for comments, open ports and unpinned images.
- Postgres shows a service only the rows of the tenant of its transaction. A service with an open table does not start.
- Keycloak with one invented login per role, a one-time code for the strong roles and a lock after five wrong passwords.
- One file says which role may do what, and a shared part for services checks each token and each endpoint against it.
- Sign-in through the gateway. The browser holds a cookie that scripts cannot read, never a token; a session ends after 30 minutes without use and after 8 hours in any case.
- A change and the message about it are stored together, and a relay sends the message to Kafka. A reader does the work of a message once, even when it comes twice; a message that fails four times is set aside.
- Each service has its own login on Kafka. It writes only to its own topics and reads only with its own groups, and one file lists all topics and says who may do what.
- Jobs that one service leaves for another travel through RabbitMQ. A job that fails comes again after a growing delay and is set aside after the ninth delivery. While RabbitMQ is away, messages for Kafka go on.
- `scripts/replay.py` sends messages that were set aside to their topic again, for a stretch of time and, if wanted, one operator. It leaves out messages older than 7 days, so nothing is done twice.
- A check refuses a change of an event that would break its readers, and `docs/events.md` lists all events.
- Platform administrators add, suspend and open operators on a page, and every service knows within seconds. Tenant administrators change the settings of their operator on another page.
- A request that is sent twice with the same key is done once, and a change made on an old state is refused instead of replacing the newer one.
- Pages and menu entries follow the permissions of the person, and a page shows who may do what.
- Shared parts for every page with a dark and a light set of colours, a gallery of all parts and checks of contrast, weight and pictures.
- Five spikes with measured results for the metric store, encrypted traps, INFORM, correlation and the live stream.
- Continuous integration with unit, integration, contract, browser, container and security jobs.
- The network of an operator is kept with regions, sites, elements, cards, ports, cells and cables. Each has a name that contains all its parents, and nothing can stand in a part of itself.
- Every past state of a resource and of a relation can be read for any moment. A name is free again after a removal, and the old history stays.
- An engineer browses the network as a tree of places, adds and changes resources, and sees what each one is joined to and what it was on any day.
- A CSV file with up to 50,000 planned resources is checked row by row before anything changes, and is then imported 500 rows at a time. An import that stops at a wrong row says so, and the repaired file can be imported again.
- Customer services are kept with what they need, for example at least 4 of 7 radio stations. A provider that something still needs cannot be removed.
- One request answers what an element carries or what a service needs, up to eight steps away, also when the network has rings.
- A map shows a region as a drawing: the core in the middle, the rest around it, always at the same places. A click shows the neighbours and the services on an element, and the same is there as a table.
- Services have a page: what each one needs is written down as groups such as "4 of 7", also for the elements of the network.
- An import can say what a row needs, in the additional column `depends_on`.
- `scripts/seed.sh` loads the invented networks of Veldmark Telecom and Ostrel Fiber through the same import.
- Each change of the inventory is a message on Kafka that keeps only the newest state; a resource removed seven days ago leaves an empty message.
- `scripts/sim.sh` breaks the invented network on purpose: 19 stories with recorded truth, from one cut fibre to a storm of 60,000 alarms. The simulator answers SNMP polls for 220 devices and sends traps, informs, syslog, VES events and performance files.
- Devices are registered as event sources with an encrypted login. Signed SNMP traps and informs of registered devices are accepted, an INFORM is answered only after Kafka has the event, and messages of everybody else are kept apart in a quarantine.
- The login of a device can be changed over up to 14 days in which both the old and the new one are good.
- Syslog lines of RFC 5424 and RFC 3164 are taken apart into their fields. Only a registered host name at its registered address counts; the line of a stranger, or of somebody who writes in a device's name from another address, goes to the quarantine.
- Devices can send syslog over TLS. A certificate of an authority that the operator has proven tells whose device it is, a connection is closed within seconds when its authority is removed, and an alert warns 14 days before a certificate ends.
- Devices can send VES events over HTTPS, one or up to 100 at once. Faultline makes the login of each device and shows its password once. An event is confirmed only after Kafka has it, and one that comes again is not stored twice.
- Every message of a device is counted once when it comes and once when it ends: published, folded, refused or lost. The numbers of each minute can be read for 35 days, and an alert fires when they do not balance. When a device sends more than 50 messages in a second, equal ones that follow each other become one event with a number.
- While Kafka is away, events of devices wait on the disk, up to 1 GiB, and are sent in their order when it is back. INFORM and VES are answered as soon as the event is safe on the disk. What does not fit is recorded for its source and minute and announced as an event, and after each restart Faultline says from when to when messages may be missing.
- A device that sends more than 500 events in a second for longer than a burst waits on the disk in a lane of its own and is sent at its share; everybody else is not delayed. Messages of unknown senders together have 100 in a second.
- Datagrams that the system drops before Faultline can read them are counted, and every operator is told in which minute messages may be missing.
- A device with an expected interval, or one that sends heartbeats, is reported as silent when nothing came for three intervals, and as back with its first message.
- A page shows what became of every message, minute by minute, what waits on the disk, what was lost and which devices are silent. While a loss is younger than an hour, every page of the operator says so.
- `scripts/spool.sh drain` waits until no event of a device is left on the disk.
- `load/trapgen/run.sh` sends traps at a fixed rate into a counting sink and says at which rate the tool itself falls behind.

### Changed

- The syslog port is no longer published on the computer, because Docker replaces the address of the sender. `scripts/seed.sh devices` registers one device, and `scripts/sim.sh syslog` sends its lines.
- Pages write out signs that a browser would hide, such as terminal codes and marks that turn the direction of a text.
