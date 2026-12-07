Header and Changelog
====================

Every space system of an XTCE file may carry a ``Header``. Yamcs reads its ``version`` and ``date`` attributes and its three sets:

``AuthorSet``
    One ``Author`` per person. Kept as written.

``NoteSet``
    One ``Note`` per free-text note. Kept as written; XTCE gives a note no structure.

``HistorySet``
    One ``History`` per release, as ``version; date; message; author``. The version must start with a digit, and the semicolon separates the fields, so a message cannot contain one.

They are returned by the Mission Database API on each space system as ``authors``, ``notes`` and ``history``.


Change notes
------------

MDBs generated with the mission tooling describe what changed between releases in the notes. Such a note starts with ``MDB-Change/1`` and a space, followed by one JSON object for one changed item of one release:

.. code-block:: text

    MDB-Change/1 {"release":"v2","change":"modified","kind":"parameter","name":"BUS_V","by":"asha","at":"2026-11-28T16:40:00Z","fields":[{"path":"type.unit","old":"V","new":"mV"}]}

``release``
    The release the change belongs to. It matches a ``History`` version once leading non-digits are dropped (``v2`` and ``2``).

``change``
    ``added``, ``modified`` or ``removed``.

``kind``
    What the item is: ``parameter``, ``telecommand``, ``parameter_report`` or ``event_report``.

``name``, ``was``
    The name of the item, and its previous name when it was renamed.

``by``, ``at``
    Who last changed the item and when (UTC). Absent when not recorded.

``fields``
    For a modified item, each field that differs: a readable ``path`` with the ``old`` and the ``new`` value. A value is a string, a number, a list, or ``null`` when the field was absent.

The note sits in the header of the space system the item belongs to. The header of the root space system carries the history of whole releases.

Yamcs does not interpret these notes. The **Mission Database** overview page of the web interface does: it lists the releases, and for the selected release the changes, which can be filtered by space system, kind of item and kind of change, and searched by name, field or value. A note that does not start with ``MDB-Change/1`` is listed as plain text.


XTCE versions
-------------

The header is the same in XTCE 1.2 and 1.3. For ``TimeAssociation``, Yamcs reads the unit names of both versions (``si_millsecond`` and ``milliseconds``, and so on).
