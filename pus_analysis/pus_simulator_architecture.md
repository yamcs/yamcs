# PUS Java simulator architecture

The simulator emulates spacecraft behavior for the Yamcs PUS examples and for direct
CCSDS frame links. See [ground architecture](pus_native_arch.md) for link configuration.

## Source map and dispatch

| Source | Purpose |
|---|---|
| [PusSimulator](../simulator/src/main/java/org/yamcs/simulator/pus/PusSimulator.java) | Constructs services, starts periodic work, dispatches TCs |
| [AbstractPusService](../simulator/src/main/java/org/yamcs/simulator/pus/AbstractPusService.java) | `executeTc`, `start`, packet creation, ST[01] helpers |
| [PusTcPacket](../simulator/src/main/java/org/yamcs/simulator/pus/PusTcPacket.java) | TC header and application-data access |
| [PusTmPacket](../simulator/src/main/java/org/yamcs/simulator/pus/PusTmPacket.java) | Ordinary TM construction, time and checksum |
| [PusTmTimePacket](../simulator/src/main/java/org/yamcs/simulator/pus/PusTmTimePacket.java) | APID-zero time report, no secondary header |
| [PusTimeEncoding](../simulator/src/main/java/org/yamcs/simulator/pus/PusTimeEncoding.java) | Configurable CUC width, P-field and simulator/UNIX epoch |
| [PusPackedFields](../simulator/src/main/java/org/yamcs/simulator/pus/PusPackedFields.java) | Packed service-data integer fields |

`PusSimulator` constructs ST[02,03,05,09,11,12,14,15,17,19,20,21,22,128,130] services. It acknowledges exported TC[131,4] commands with ST[01] reports. ST[06] is a proposal. Its `doStart()` creates one `ScheduledThreadPoolExecutor(1)`, schedules command
processing every 200 ms, and starts the services requiring periodic work. Long blocking sleeps
would delay every service; retrieval and sequence work use cancellable scheduled tasks.

A service extends `AbstractPusService`, implements `executeTc(PusTcPacket)`, and overrides
`start()` if needed. `newPacket(subtype, userDataLength)` uses the simulator's time encoding.
Use `ack_start`, `nack_start`, `ack_completion`, and `nack_completion` for ST[01] reports;
progress helpers also exist. Check error constants in the actual service: their values are
not a universal cross-service enumeration.

## Packet layouts

Offsets count from the start of the CCSDS packet. The examples use explicit CUC with P-field
`0x2F` and eight encoded bytes. The implicit CUC profile uses P-field `0x2E` and six encoded bytes.

| Packet | Layout | Explicit CUC offset | Implicit CUC offset |
|---|---|---:|---:|
| PUS TC | 6-byte primary + 5-byte secondary + TC spare (4 bytes in the examples) + service data + optional CRC | 15 | 15 |
| Ordinary TM | 6-byte primary + 7 fixed secondary bytes + CUC + TM spare (4 bytes in the examples) + service data + optional CRC | 25 | 23 |
| APID-zero time TM | 6-byte primary + 1-byte rate exponent + CUC + optional CRC | Time at 7 | Time at 7 |

Ordinary TM and TC service type and subtype are at bytes 7 and 8. CCSDS packet length is the
total number of bytes minus seven. The spare field follows the TC source ID or TM CUC time.
ST[11], ST[15], and ST[130] TM use two big-endian unsigned 16-bit pagination fields. The other
services and TC wrappers put zeros there. The APID-zero time packet uses its own header layout.

The TM and TC spare widths are separate settings of the simulator's `pus` block, held in
`PusPacketConfig`:

| Option | Values | Default |
|---|---|---|
| `spareBytes` | width of both spare fields, unless one of the two options below is set | `4` |
| `tmSpareBytes` | `0` or `4`: the paginated reports need four bytes | `spareBytes` |
| `tcSpareBytes` | any whole number of bytes, `0` to `64` | `spareBytes` |

The TC width applies to every TC the simulator parses or builds: top-level, embedded in
TC[11,4]/TC[22,4], stored by ST[19] and ST[21]. Keep it equal to the postprocessor's
`spareBytes` and to the MDB.

`SimulatorCommander` checks both widths with the rules of `PusPacketConfig` when the Yamcs
service starts, so a wrong value stops the instance, not only the simulator process. The error
names the key the width came from. `spareBytes` sets the TM width too: a value meant for the TC
alone, such as `8`, is rejected unless `tmSpareBytes` is also set. When both `tmSpareBytes` and
`tcSpareBytes` are set, `spareBytes` is unused; it must still be `0` to `64`.

## Schedule identifiers

ST[11] and ST[22] take their sub-schedule and group ID layout from the `pus.pus11` and
`pus.pus22` blocks (`Pus11ScheduleConfig`, `Pus22ScheduleConfig`):

```yaml
pus:
  pus11:
    subScheduleId: {enabled: true, bytes: 1, default: 0}
    groupId: {enabled: true, bytes: 1, default: 0}
  pus22:
    subScheduleId: {enabled: true, bytes: 1}
    groupId: {enabled: true, bytes: 1}
```

As in the command postprocessor, only `enabled: true` puts an ID on the wire; a block without
`enabled`, `enabled: false`, or no ID block leaves it out, and so does no `pus11` or `pus22`
block at all. The example configurations switch both IDs on, one byte each, to match the example MDBs.
A disabled ID is absent from the insert request, the filters and the detail and summary reports,
does not gate the release of activities, and the requests that manage it (TC[n,18/20/21] for
sub-schedules, TC[n,22–26] for groups) fail their start with the invalid-subtype code
(ECSS-E-ST-70-41C §6.11, §6.22).

An enabled ID takes 1 to 8 bytes, and its default must fit in them. `SimulatorCommander` checks
this with `PusScheduleId.check` when the Yamcs service starts, so a wrong value stops the
instance. The error names the key, for example `pus -> pus22 -> groupId -> bytes`. The width
and default of a disabled ID are not checked.

The simulator packet buffer methods expose the service data alone. Use `getUserDataOffset()`
when indexing a TM packet and keep the active MDB in sync with the configured spare width and
CUC layout. The frame receiver and the packet preprocessor each validate their own checksums.

Service-data APIDs in ST[11,14,15,17] currently use `/dt/pus_report_apid` (11 bits), and request
sequence counts use `/dt/pus_report_seqcount` (14 bits). Fields are packed without per-field
byte padding. ST[19]'s event-system `app_process_id` remains a uint16 mission field. Keep these
service layouts distinct from the fixed 11-bit primary-header APID.

## Packet store identifiers

ST[15] takes the type and size of its packet store ID, and the mission's stores, from the
`pus.packetStores` block (`PusPacketStoreIds`). Set them as in the ground MDB, which describes
every packet store ID as an enumeration of the stores with an unsigned integer encoding:

```yaml
pus:
  packetStores:
    idType: TEXT        # or UINT
    idSize: 8           # characters for TEXT, bits for UINT
    stores:
      - label: Housekeeping
        id: HKDATA
      - label: Events
        id: EVENTS
```

| Option | Values | Default |
|---|---|---|
| `idType` | `TEXT`: N ASCII characters padded on the right with spaces (0x20); `UINT`: an unsigned big-endian integer of N bits | required |
| `idSize` | N: 1 to 8 characters for `TEXT`, 1 to 64 bits for `UINT` | required |
| `stores` | `label` and `id` of each store. A `TEXT` id is a YAML string of 1 to N printable characters (quote one that YAML would read as a number or a boolean); a `UINT` id is a number, or a decimal or `0x` string | no list |

Without the block, store IDs are one-byte numbers, as in the example MDBs.

Every TC[15,x] the simulator parses and every TM[15,x] it produces carries the ID with this type
and size, read and written at bit level: a `UINT` size that is not a whole number of bytes shifts
the fields after it, as the ground MDB packs them. `HKDATA` with size 8 is
`48 4B 44 41 54 41 20 20` on the wire. Stores exist only in memory, keyed by the ID's bits, and the
simulator starts with none: TC[15,20] creates them. With a `stores` list, TC[15,20] can create only
those IDs; any other is rejected like a request naming a store that does not exist, with
completion failure code 5. Without a list, any ID of the type and size can be created. The labels
only name the stores in the simulator log.

ST[130] packet-store dump slots keep their 8-bit slot ID, so a slot cannot carry a `TEXT` store
ID. `PusPacketStoreIds.storeForDumpSlot` gives the store a slot names:

- With a `stores` list, slot N names the N-th listed store, counted from 1 in configuration
  order. With the list above, slot 1 is `HKDATA` and slot 2 is `EVENTS`. Slot 0 and a slot past
  the last store name no store.
- Without a list, slot N names the store whose ID is N, as with the one-byte IDs of the example
  MDBs. With `idType: TEXT`, that is the text ID whose integer value is N, so a slot cannot name
  a store of two or more printable characters. List the stores to dump them by position.

A slot that names no store, or a store not yet created, is an unknown dump slot: TC[130,20]
fails its start. TM[130,22] reports the slot ID, not the store ID. This mapping is provisional
(marked `FIXME` in the code) until the mission defines how a slot ID names a packet store.

## Outgoing TM, storage and forwarding

`transmitRealtimeTM()` performs these steps in order:

1. Fill the packet checksum when enabled.
2. Apply ST[130] storage eligibility and submit eligible packets to ST[15].
3. Apply both ST[130] transmission eligibility and ST[14] forwarding controls.
4. Send eligible packets through the configured TCP or frame link.

ST[15] retrieval and ST[130] packet-store dump slots use `sendStoredPacket()` to replay finalized
bytes. ST[09] sends directly through the configured link. ST[14] applies application-process,
housekeeping, diagnostic, and event forwarding controls. An empty ST[15] application-process
selection table captures no packets. Enable storage and configure selection before expecting
the store to fill.

## Nested structures in XTCE

TC aggregate arrays use sibling `ArgumentInstanceRef` counts. For TM, a structured aggregate
with nested arrays can use `Yamcs:AggregateMember`; see the complete
[AggregateMemberValue guide](aggregate_member_value.md).

The existing example PUS MDBs instead use repeated containers for many variable reports.
Their dynamic count/length references now use the latest decoded occurrence when `instance`
is omitted. An explicit `instance="0"` deliberately selects the first occurrence from packet
start. Aggregate-member dimensions instead access in-progress aggregate members and preserve
a nested value structure; they are not required for the ordinary repeated-container lookup.

## Cross-service behavior

| Service | State / coupling |
|---|---|
| ST[03] | HK/diagnostic structure registries and periodic reports |
| ST[05]/ST[19] | `Pus5Service` directly calls `pus19Service.onEvent`; no separate event bus |
| ST[12] | Monitoring definitions sample simulator data and raise ST[05] events |
| ST[14] | In-memory forwarding configurations, central TM gate |
| ST[15] | Per-store contents and selection, scheduled retrieval |
| ST[20] | In-memory uint16 ID → uint32 value map |
| ST[21] | In-memory sequence/file maps and cancellable execution chain |
| ST[128] | TLE set, report and checksum validation |
| ST[130] | TM mode, structure eligibility, event overlays and timed pass slots |
| ST[131] | ST[01] verification for TC[131,4] |

## Flight MDB telemetry

Configure the simulator's MDB the same way as the Yamcs instance's: set `pus.telemetry.mdbSpec`
to the name of a loader tree in `etc/mdb.yaml`, or give the tree inline as `pus.telemetry.mdb`
(a list of loaders with optional `subLoaders`). Configure exactly one of the two.
The pacing options are `housekeepingPeriodMillis` and `eventPeriodMillis`.

The simulator registers the fixed-size
typed TM[3,25/26] reports by APID, subtype and structure ID. A period of 200 ms staggers
the whole catalog in a cycle, so each of 153 entries repeats approximately every 30.6 seconds.
ST[03] schedule changes and ST[130] generation controls apply to those registrations.
TM[5,1–4] rotates through typed events, and ST[05] enable or disable commands act on the
event IDs for the addressed APID. Emitted events notify ST[19] and ST[130]. The report values
are synthetic and the service data is laid out using the loaded MDB. The simulator checks the
MDB source-data offset against the configured CUC and spare-field widths at startup.
A restriction on the packet's secondary header flag (`secondary_header` or `SecHdrFlag`, any letter
case) is met with the flag set, as every simulated ST[03] and ST[05] report has a secondary header.
A report that requires the flag absent, or whose flag value cannot be read, is skipped with a warning
(`PusMdbTelemetry`).

ST[19] and ST[21] release stored embedded TCs through `PusSimulator.processTc()`. Those releases
produce TM verification reports, but do not automatically create independently issued ground
commands in command history. The flight-like target behavior is modeled in Java; the ground
encodes TCs and decodes reports through the configured MDB.

## Build and run

See [build and verification](pus_native_arch.md#build-and-verification). Tests that pass without
running a live example are distinct from manual end-to-end checks. Service pages describe
current layouts and remaining deviations; consult the [review index](README.md) before copying
older research snippets into a mission MDB.
