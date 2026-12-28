# ADR-015: A device is who can prove it, not where it sends from

Status: accepted, 2026-12-27

## Context

Many operators share one address that receives events. Each event has to end up with the right operator, or one of them reads the outages of another. An event over UDP carries the address of its sender, which anybody can write, and which Docker and NAT rewrite on the way.

## Decision

**Proof first.** With SNMP version 3 a device is its engine ID and a user whose key made the digest of the message. With TLS it is the common name in a certificate of an authority that belongs to the operator, with HTTP it will be the login. The address is stored with the event as information.

**One engine ID, one source.** `engine_owner` has the engine ID as its key over all operators. The user name is not part of it, because the receiver keeps one clock per engine ID: a second operator with a user of its own on the same engine ID could push that clock forward and lock the real device out.

**Names of our own for INFORM.** In an INFORM the engine ID is ours and the same for every device, so only the user name is left to tell operators apart. We make that name. It counts for INFORMs only, and the user of a device that sends traps counts for traps only. Our own engine ID cannot be registered as the one of a device.

**Two users while a login changes.** The receiver knows one key per engine and user, so new passphrases always come with a new user name. For up to 14 days a source has both users, and we note when each was last seen. A person ends the change. When that would lock devices out, the answer is a refusal that names them, until the person says it is meant. The change can also be given up, which keeps the old user.

**An authority counts after a proof.** The certificate of an authority is no secret: a second operator could register it and receive the lines of its devices. So the owner signs a certificate for a code that we choose. Only a proven authority takes part in a connection, and the nearest one in the chain decides whose device it is. One key can be proven once over all operators, because a certificate does not tell two authorities with the same key apart.

**Checked for as long as the connection lives.** A connection can stay open for months. Every 10 seconds each one is compared again with the authorities and the clock, and closed when its authority was removed or a certificate ended. Lists of revoked certificates are not read.

**Addresses only where nothing else exists.** Version 2c and plain syslog prove nothing. Both need an address inside a range that the platform gave to that operator, and their events carry the trust `LOW`. Version 2c is also off until the operator allows it. A syslog source is the host name in the line together with the address it came from: RFC 5424 asks the receiver not to take the address alone, and the name alone is a word that anybody can write.

**A password of ours for VES.** The format asks for a user name and a password in each request. We make both: a password that people choose is used twice and can be guessed. After 5 wrong ones in a minute the address waits, and only this address, so that nobody can lock a device out from elsewhere.

**The refusal does not name the other side.** An engine ID or address that is taken gives 409 without saying by whom. A platform administrator can look it up.

## Rejected

- **The address as identity**: forged with one line of code, and wrong behind NAT.
- **Engine ID and user as the key**: allows the attack on the clock above.
- **Naming the known authorities in the handshake**: tells every caller who our customers are.
- **A port for each operator**: more open ports, and still no proof.

## Consequences

- Whoever registers an engine ID first holds it until a platform administrator decides, even when it is not theirs. They receive nothing with it, because they do not have the device's keys.
- A certificate that was stolen from a device is good until it ends or until its common name stands in no source.
- A replaced device has a new engine ID and needs a change of its source.
- An operator has to be given address ranges before its first version 2c or syslog device.
