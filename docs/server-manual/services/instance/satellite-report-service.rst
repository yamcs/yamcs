Satellite Report Service
========================

Collects the PUS reports that the spacecraft sends in answer to a request: the ST[11] schedule reports, the ST[15]
packet store reports and the ST[130] reports, 17 report types in all. Each report is attributed to the request that
asked for it, its pages are put together, and the result is archived as complete, partial, ambiguous or without
response. The web UI shows the reports on the Satellite Reports page.

A report is decoded with the instance MDB. Each page keeps its generation and reception times, APID and source
sequence count.


Class Name
----------

:javadoc:`org.yamcs.pus.report.SatelliteReportService`


Configuration
-------------

This service is defined in :file:`etc/yamcs.{instance}.yaml`. Start a ``CommandHistoryRecorder`` for the command
history stream before it. Only one Satellite Report Service is allowed per instance. Example:

.. code-block:: yaml

    services:
      - class: org.yamcs.archive.CommandHistoryRecorder
      - class: org.yamcs.pus.report.SatelliteReportService
        args:
          telemetryStream: tm_realtime
          commandHistoryStream: cmdhist_realtime
          responseTimeoutMillis: 30000
          scheduledExecutionAck: Verifier_Execution
          spaceSystems: [/MySat/OBC]


Configuration Options
---------------------

telemetryStream (string)
    **Required.** The live telemetry stream that carries the reports. The stream's root container, or the MDB root
    container when the stream has none, is used to decode them.

commandHistoryStream (string)
    **Required.** The live command history stream that carries the requests.

responseTimeoutMillis (integer)
    **Required.** How long the pages of a report are collected after its request is sent, or executed for a scheduled
    request. Must be positive.

callbackReorderMillis (integer)
    How long a received packet waits before it is attributed, so that the command history of its request can arrive
    first. A page may also arrive this long before the request's ``Sent`` acknowledgement. Default: ``250``

telemetryLink (string)
    Only packets received on this link are collected. Default: any link.

scheduledExecutionAck (string)
    The command history acknowledgement that marks the execution of a scheduled request, for example
    ``Verifier_Execution``. It must start with ``Verifier_``. A scheduled request is collected only with this option,
    or when ``correlation`` names its request echo.

telemetryApid (integer)
    Only report packets of this APID are collected. Default: ``-1`` (any APID).

commandApid (integer)
    Only requests sent with this APID are followed. Default: ``-1`` (any APID).

spaceSystems (list of strings)
    The qualified names of the space systems whose reports are collected, for example one per on-board computer.
    Every one of them must be a space system of the MDB. Default: the space system of the root container.

reportProfiles (map)
    MDB names that differ from the defaults, keyed by report type (``"<service>-<subtype>"``, for example ``"15-23"``).
    Each entry takes ``container``, ``pageNumberParameter``, ``totalPagesParameter`` and ``payloadParameter``. A
    relative name is looked up in each configured space system. A qualified name (starting with ``/``) is allowed only
    with one space system.

correlation (map)
    Request echoes, keyed by report type. Each entry takes ``telemetryParameter``, a scalar parameter of the report
    that echoes the request, and either ``commandArgument`` or ``commandHistoryAttribute``, the value it must equal.
    Pages are then attributed by this value, so the pages of overlapping requests are kept apart.


Reports and MDB names
---------------------

The service looks for each report's container and payload parameter by these default names, in each configured
space system:

.. list-table::
    :header-rows: 1
    :widths: 15 45 25 15

    * - Report
      - Container
      - Payload parameter
      - Requests
    * - TM[11,10]
      - ``time_based_schedule_detail_report``
      - ``scheduled_activity_details``
      - TC[11,9], TC[11,11], TC[11,16]
    * - TM[11,13]
      - ``time_based_schedule_summary_report``
      - ``scheduled_activity_summaries``
      - TC[11,12], TC[11,14], TC[11,17]
    * - TM[11,19]
      - ``time_based_subschedule_status_report``
      - ``subschedule_statuses``
      - TC[11,18]
    * - TM[11,27]
      - ``time_based_scheduling_group_status_report``
      - ``scheduling_group_statuses``
      - TC[11,26]
    * - TM[15,6]
      - ``application_process_storage_control_configuration_report``
      - container name + ``_data``
      - TC[15,5]
    * - TM[15,13]
      - ``packet_store_content_summary_report``
      - container name + ``_data``
      - TC[15,12]
    * - TM[15,19]
      - ``packet_store_status_report``
      - container name + ``_data``
      - TC[15,18]
    * - TM[15,23]
      - ``packet_store_configuration_report``
      - container name + ``_data``
      - TC[15,22]
    * - TM[15,36]
      - ``housekeeping_report_storage_control_configuration_report``
      - container name + ``_data``
      - TC[15,35]
    * - TM[15,38]
      - ``diagnostic_report_storage_control_configuration_report``
      - container name + ``_data``
      - TC[15,37]
    * - TM[15,40]
      - ``event_report_blocking_storage_control_configuration_report``
      - container name + ``_data``
      - TC[15,39]
    * - TM[130,4]
      - ``current_tm_node_report``
      - ``current_tm_mode_report``
      - TC[130,3]
    * - TM[130,8]
      - ``table_report``
      - ``table_report``
      - TC[130,7]
    * - TM[130,14]
      - ``event_overlay_config_report``
      - ``event_overlay_config_report``
      - TC[130,13]
    * - TM[130,16]
      - ``event_overlays_status_report``
      - ``event_overlays_status_report``
      - TC[130,15]
    * - TM[130,18]
      - ``active_tm_config_report``
      - ``active_tm_config_report``
      - TC[130,17]
    * - TM[130,22]
      - ``pass_state_report``
      - ``pass_state_report``
      - TC[130,21]

Every report is optional. A mission implements only the reports it needs, so the service starts when the MDB leaves
some out: a missing report is logged and not collected, and its requests are not followed. A ``reportProfiles`` or
``correlation`` entry for a report type asks for that report, even an entry without keys, so its container is then
required in every configured space system. A configured space system without any of the reports is logged. The
service fails to start when no configured space system has any of them.

A request is followed only for the report of its own space system, the configured space system that holds the
request command. When that space system lacks the report, the request is not followed, even if another configured
space system has the report. A command outside every configured space system is followed only when a single space
system has the report.

At start the service checks the payload members it reads, and these fixed widths: the embedded TC header fields of
TM[11,10] (3, 1, 1, 11, 2, 14 and 16 bits), the request ID of TM[11,13] (source ID 16, APID 11 and sequence count 14
bits), and the current slot ID and slot IDs of TM[130,22] (8 bits). All are unsigned integers.


Pages
-----

A long report is sent in pages. Each page carries its page number and the total page count in the spare field of the
TM secondary header. The service reads them from the parameters ``spare_s<service>_page_number`` and
``spare_s<service>_total_pages``, for example ``spare_s15_page_number`` for the ST[15] reports. Each must be an
unsigned integer with a 16-bit encoding, entered in the report container or one of its base containers.

A report is unpaged when its container and base containers have neither parameter, and its ``reportProfiles`` entry
names no page parameter. Each packet of an unpaged report is a whole report, page 1 of 1, and the spare field is not
read. Such a report must fit in one packet. A second packet with other rows in the same response window
cannot be placed, so the report is recorded as partial. The service fails to start when a report has only one of the
two parameters. When ``reportProfiles`` names either page parameter of a report, both must be in the report.

A report is complete when every page from 1 to the total page count has arrived in the response window, the pages
agree on the total, and a report of several pages is not empty. It is partial when pages are missing or disagree,
ambiguous when a page could belong to more than one request, and without response when nothing arrived.
