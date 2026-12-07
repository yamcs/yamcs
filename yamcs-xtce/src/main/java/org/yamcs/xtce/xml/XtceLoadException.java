package org.yamcs.xtce.xml;

import javax.xml.stream.Location;

/**
 * unchecked exception thrown from the XTCE loader.
 * 
 * It keeps a reference to the file and the location in the file where the error occurs.
 *
 */
public class XtceLoadException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    final Location location;
    final String fileName;

    public XtceLoadException(String fileName, Location location, String message) {
        super(message);
        this.location = location;
        this.fileName = fileName;
    }

    /**
     * The file where the error occurred. This may be an included file rather than the top-level file.
     */
    public String getFileName() {
        if (location != null && location.getSystemId() != null) {
            return location.getSystemId();
        }
        return fileName;
    }

    public Location getLocation() {
        return location;
    }
}
