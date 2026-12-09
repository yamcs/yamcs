package org.yamcs.xtce;

import java.io.Serializable;

/**
 * Capture creation or change history of document.
 *
 * DIFFERS_FROM_XTCE XTCE only has one free-form string field. Entries read from XTCE have only the message set.
 */
public class History implements Serializable, Comparable<History> {

    private static final long serialVersionUID = 1L;

    private String version;
    private String date;
    private String message;
    private String author;

    public History(String version, String date, String message, String author) {
        if(version == null)
            throw new IllegalArgumentException("Version can not be null");
        if(!version.matches("[0-9]+.*"))
            throw new IllegalArgumentException("Invalid version format '" + version + "'");
        this.version = version;
        this.date = date;
        this.message = message;
        this.author = author;
    }

    /**
     * Creates an entry consisting only of a free-form message
     */
    public History(String message) {
        this.message = message;
    }

    public String getVersion() {
        return version;
    }

    public String getDate() {
        return date;
    }

    public String getMessage() {
        return message;
    }

    public String getAuthor() {
        return author;
    }

    @Override
    public String toString() {
        if (version == null) {
            return message;
        }
        return version + "; " + date + (message != null ? "; " + message : "");
    }

    @Override
    public int compareTo(History o) {
        if (o == null) return 1;
        if (version == null || o.version == null) {
            // entries without version are equivalent, such that a stable sort preserves their order
            return Boolean.compare(version != null, o.version != null);
        }
        String[] parts = version.split("\\.");
        String[] oparts = o.version.split("\\.");
        int len = Math.max(parts.length, oparts.length);
        for (int i = 0; i < len; i++) {
            try {
                int part = (i < parts.length) ? Integer.parseInt(parts[i]) : 0;
                int opart = (i < oparts.length) ? Integer.parseInt(oparts[i]) : 0;
                if (part < opart) return -1;
                if (part > opart) return 1;
            } catch (NumberFormatException e) {
                int c = parts[i].compareTo(oparts[i]);
                if (c != 0) return c;
            }
        }
        return 0;
    }
}
