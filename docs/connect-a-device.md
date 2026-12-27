# Connect a device

Faultline takes events only from devices that somebody registered. The page is **Event sources**; network engineers and tenant administrators may use it. Everything else that arrives is kept apart in the quarantine for 30 days, where a platform administrator can look at it.

| The device sends | Port on `intake` | How it is known |
|---|---|---|
| SNMP version 3 traps | 1162/udp | its engine ID and a signed login |
| SNMP version 3 informs | 1162/udp | a user name that Faultline makes, and a signed login |
| SNMP version 2c traps | 1162/udp | community and address, only when the operator allows it |
| Syslog over UDP | 5514/udp | the host name in the line and the address it came from |

Who owns an engine ID and what is refused: [the vault and the listener](security/vault.md). Why an address alone is never enough: [ADR-015](adr/015-who-a-device-is.md).

## Syslog over UDP

1. A platform administrator gives the operator its address ranges once, with `PUT /api/intake/v1/tenant-source-ranges/{tenantId}`.
2. Add an event source of the kind **Syslog** with the host name exactly as the device writes it, capital letters aside, and the address it sends from.
3. Choose the time zone of the device if it writes the old format.
4. Point the device to `intake`, port 5514/udp, press **Test** and let it send a line.

Both formats are read, RFC 5424 and the older RFC 3164. The old one names neither year nor zone: Faultline takes the zone of the source and the year that puts the line nearest to the time it arrived. A line without a usable priority, or with a head that cannot be read in full, is kept with the mark `PARTIAL`, and nothing of it is lost. A line without a readable host name cannot be tied to a device and goes to the quarantine.

A line has room for 8,192 bytes; what is longer is cut and marked.

## Nothing arrives

| The quarantine says | What to do |
|---|---|
| Its host name is registered at another address | Compare the address in the quarantine with the source. Behind NAT the address changes |
| No switched-on source has its host name and address | Compare the host name with the source, see whether the source is switched off, or see whether the address still lies in the ranges of the operator |
| Nothing at all | The line did not reach `intake`: look at the route, the port and the firewall |

The operator does not see the quarantine, and a wrong address is not shown at the source: ask the platform administrator.
