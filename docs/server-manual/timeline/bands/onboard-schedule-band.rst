On-board Schedule Band
======================

This band shows the entries of an :doc:`on-board scheduler <../../services/instance/onboard-scheduler>` as milestones at their release time. The color is the one of the on-board state on the On-board schedule page. An entry waiting to be deleted on board is shown faded; deleted entries are not shown. The band is updated live.

Hovering an entry shows its details. Clicking it opens the entry on the On-board schedule page, where it can be changed; the band itself is read-only.

The band can be created only if the instance has an on-board scheduler. Its content requires the system privilege ``ReadOnboardSchedule``.


Configuration Options
---------------------

Scheduler
    The on-board scheduler whose entries are shown. Only asked if the instance has more than one.
