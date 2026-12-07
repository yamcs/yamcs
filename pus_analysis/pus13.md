# PUS ST[13] — Large packet transfer

Reviewed against commit `90d4a3d1c` on 2026-11-18. The Yamcs ground example encodes uplink
fragments and decodes downlink parts with [pus13.xml](../examples/pus/src/main/yamcs/mdb/pus13.xml).
The simulator does not implement the service (see [Simulator](#simulator)).

## Message and application-data layouts

All fields below are after the full PUS header: TC application data begins at byte 11;
ordinary TM source data begins at byte 21 with default time encoding. Each packet also has
its outer CRC. These offsets are not part of ST[13]'s service data.

| Message | Application/source data in this example |
|---|---|
| TM[13,1], TM[13,2] | `transaction_id:u16`, `part_seq_num:u16`, `part_data:64 bytes` |
| TM[13,3] | `transaction_id:u16`, `part_seq_num:u16`, `part_len_last:u8`, `part_data_last:part_len_last bytes` |
| TC[13,9], TC[13,10] | `transaction_id:u16`, `part_seq_num:u16`, `part_data:64 bytes` |
| TC[13,11] | `transaction_id:u16`, `part_seq_num:u16`, `part_len:u8`, `part_data_last:part_len bytes` |
| TM[13,16] | `transaction_id:u16`, `failure_reason:u8` |

Non-last parts are fixed at 64 bytes. Last-part length is explicitly encoded and the binary
size is `length × 8`; the command length argument permits 1–64. Omitting `SizeInBits` is not
used to infer a last TM part's size. The original claim that Yamcs automatically consumes
remaining packet bytes for this case was unsupported.

**Wire-format deviation:** the extra last-part length byte is present in the shipped
MDB. The original service analysis describes the standard last-part size as
deduced from the surrounding packet. An explicit extra byte must therefore be treated as an
example-specific deviation requiring ICD agreement, not as universally conformant framing.
No wire-format change is made by this documentation review.

## Simulator

The simulator does not implement ST[13]; large transfers use CFDP. `Pus13Service` was removed on
2026-12-04. A TC[13,x] gets its ST[01] acceptance report and is then logged as an unknown command
type, with no further reports, as for any other service the simulator does not carry.

## Ground responsibility and checks

The operator/client must build and split a valid large command into the explicit fragment
commands. The example does not automatically fragment arbitrary commands or reassemble
received TM into a new ground packet. XTCE decoding of individual parts does not provide
those orchestration features.

Without simulator support, these checks need a spacecraft or another TM/TC source: transaction
and part ordering of TM[13,1/2/3], the last-part length, a missing continuation, a sequence gap,
a new transaction replacing an active one, and TM[13,16] with the ST[01] reports.
Large-packet sizing, the added length byte, timeout policy and one-transaction limit remain
mission-specific constraints.
