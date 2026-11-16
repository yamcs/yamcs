package org.yamcs.xtce.xml;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.regex.Pattern;

import javax.xml.namespace.QName;
import javax.xml.stream.Location;
import javax.xml.stream.XMLEventFactory;
import javax.xml.stream.XMLEventReader;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.events.Attribute;
import javax.xml.stream.events.StartElement;
import javax.xml.stream.events.XMLEvent;

/**
 * {@link XMLEventReader} that resolves XInclude ({@code xi:include}) elements while streaming.
 * <p>
 * Included documents are spliced into the event stream: the root element of an included XML document (and its
 * content) replaces the {@code xi:include} element. With {@code parse="text"}, the content of the included file is
 * inserted as character data. Events keep the location (file, line, column) of the file they originate from.
 * <p>
 * Supported is a subset of XInclude 1.0:
 * <ul>
 * <li>{@code href} is a path, relative to the including file. Only local files can be included.</li>
 * <li>{@code parse} is either {@code xml} (default) or {@code text}.</li>
 * <li>{@code encoding} is used for text includes (default UTF-8).</li>
 * <li>{@code xi:fallback}: if the file cannot be read, the content of the fallback element is used instead.</li>
 * <li>{@code xpointer} is not supported.</li>
 * </ul>
 * Adjacent character events are merged into one, also across include boundaries.
 */
public class XIncludeEventReader implements XMLEventReader, AutoCloseable {

    public static final String XINCLUDE_NS = "http://www.w3.org/2001/XInclude";

    private static final QName HREF = new QName("href");
    private static final QName PARSE = new QName("parse");
    private static final QName ENCODING = new QName("encoding");
    private static final QName XPOINTER = new QName("xpointer");

    // URI scheme, at least two characters so that Windows drive letters are not considered a scheme
    private static final Pattern URI_SCHEME = Pattern.compile("^[a-zA-Z][a-zA-Z0-9+.-]+:");

    private final XMLInputFactory inputFactory;
    private final XMLEventFactory eventFactory = XMLEventFactory.newInstance();
    private final Deque<Frame> stack = new ArrayDeque<>();
    private final Set<Path> includedFiles = new LinkedHashSet<>();

    private XMLEvent rawPeeked;
    private XMLEvent peeked;

    public XIncludeEventReader(XMLInputFactory inputFactory, String fileName)
            throws IOException, XMLStreamException {
        this.inputFactory = inputFactory;
        Path file = Paths.get(fileName).toAbsolutePath().normalize();
        stack.push(openFrame(file, fileName));
    }

    /**
     * Returns the files that were included so far, in the order they were encountered. This also contains files that
     * could not be read (and for which the fallback was used).
     */
    public Set<Path> getIncludedFiles() {
        return Collections.unmodifiableSet(includedFiles);
    }

    @Override
    public XMLEvent nextEvent() throws XMLStreamException {
        XMLEvent event = peek();
        if (event == null) {
            throw new NoSuchElementException();
        }
        peeked = null;
        return event;
    }

    @Override
    public XMLEvent peek() throws XMLStreamException {
        if (peeked == null) {
            peeked = readMerged();
        }
        return peeked;
    }

    @Override
    public boolean hasNext() {
        try {
            return peek() != null;
        } catch (XMLStreamException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public Object next() {
        try {
            return nextEvent();
        } catch (XMLStreamException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public String getElementText() throws XMLStreamException {
        StringBuilder sb = new StringBuilder();
        while (true) {
            XMLEvent event = nextEvent();
            if (event.isEndElement()) {
                return sb.toString();
            } else if (event.isCharacters()) {
                sb.append(event.asCharacters().getData());
            } else if (event.isStartElement()) {
                throw new XMLStreamException("Unexpected start element in text-only element", event.getLocation());
            }
        }
    }

    @Override
    public XMLEvent nextTag() throws XMLStreamException {
        while (true) {
            XMLEvent event = nextEvent();
            if (event.isStartElement() || event.isEndElement()) {
                return event;
            } else if (event.isCharacters() && !event.asCharacters().isWhiteSpace()) {
                throw new XMLStreamException("Unexpected non-whitespace text", event.getLocation());
            } else if (!event.isCharacters()
                    && event.getEventType() != XMLStreamConstants.COMMENT
                    && event.getEventType() != XMLStreamConstants.PROCESSING_INSTRUCTION) {
                throw new XMLStreamException("Expected start or end element", event.getLocation());
            }
        }
    }

    @Override
    public Object getProperty(String name) {
        return stack.isEmpty() ? null : stack.getLast().reader.getProperty(name);
    }

    @Override
    public void close() throws XMLStreamException {
        XMLStreamException error = null;
        while (!stack.isEmpty()) {
            try {
                stack.pop().close();
            } catch (XMLStreamException e) {
                error = e;
            }
        }
        if (error != null) {
            throw error;
        }
    }

    /**
     * Returns the next event, merging consecutive character events
     */
    private XMLEvent readMerged() throws XMLStreamException {
        XMLEvent first = readRaw();
        if (first == null || !first.isCharacters()) {
            return first;
        }
        StringBuilder sb = null;
        while (true) {
            if (rawPeeked == null) {
                rawPeeked = fetchRaw();
            }
            if (rawPeeked == null || !rawPeeked.isCharacters()) {
                break;
            }
            if (sb == null) {
                sb = new StringBuilder(first.asCharacters().getData());
            }
            sb.append(rawPeeked.asCharacters().getData());
            rawPeeked = null;
        }
        if (sb == null) {
            return first;
        }
        eventFactory.setLocation(first.getLocation());
        return eventFactory.createCharacters(sb.toString());
    }

    private XMLEvent readRaw() throws XMLStreamException {
        if (rawPeeked != null) {
            XMLEvent event = rawPeeked;
            rawPeeked = null;
            return event;
        }
        return fetchRaw();
    }

    /**
     * Returns the next event from the stack of readers, processing include elements
     */
    private XMLEvent fetchRaw() throws XMLStreamException {
        while (!stack.isEmpty()) {
            Frame frame = stack.peek();
            if (!frame.hasNext()) {
                if (frame.kind == Kind.MAIN) {
                    return null;
                }
                stack.pop().close();
                continue;
            }
            XMLEvent event = frame.nextEvent();

            // Of an included document, only pass the root element and its content
            if (frame.kind == Kind.INCLUDED && frame.depth == 0 && !event.isStartElement()) {
                if (event.isEndDocument()) {
                    stack.pop().close();
                }
                continue;
            }

            if (event.isStartElement() && isInclude(event.asStartElement())) {
                XMLEvent textEvent = processInclude(frame, event.asStartElement());
                if (textEvent != null) {
                    return textEvent;
                }
                continue;
            }

            if (frame.kind == Kind.INCLUDED) {
                if (event.isStartElement()) {
                    frame.depth++;
                } else if (event.isEndElement()) {
                    frame.depth--;
                }
            }
            return event;
        }
        return null;
    }

    private static boolean isInclude(StartElement element) {
        QName name = element.getName();
        return XINCLUDE_NS.equals(name.getNamespaceURI()) && "include".equals(name.getLocalPart());
    }

    /**
     * Processes an include element. The element (and its children, e.g. fallback) is consumed from the frame reader.
     * <p>
     * For XML includes (or when the fallback is used) a new frame is pushed and null is returned. For text includes,
     * the resulting character event is returned.
     */
    private XMLEvent processInclude(Frame frame, StartElement element) throws XMLStreamException {
        Location location = element.getLocation();
        String href = attributeValue(element, HREF);
        String parse = attributeValue(element, PARSE);
        String encoding = attributeValue(element, ENCODING);
        String xpointer = attributeValue(element, XPOINTER);

        List<XMLEvent> fallback = null;
        boolean inFallback = false;
        int depth = 1;
        while (depth > 0) {
            XMLEvent event = frame.nextEvent();
            if (event.isStartElement()) {
                depth++;
                QName name = event.asStartElement().getName();
                if (depth == 2 && XINCLUDE_NS.equals(name.getNamespaceURI())) {
                    if (!"fallback".equals(name.getLocalPart())) {
                        throw error(frame, event.getLocation(),
                                "xi:include: unexpected element xi:" + name.getLocalPart());
                    }
                    if (fallback != null) {
                        throw error(frame, event.getLocation(), "xi:include: more than one xi:fallback element");
                    }
                    fallback = new ArrayList<>();
                    inFallback = true;
                    continue;
                }
            } else if (event.isEndElement()) {
                depth--;
                if (depth == 1 && inFallback) {
                    inFallback = false;
                    continue;
                }
            }
            if (inFallback) {
                fallback.add(event);
            }
        }

        if (xpointer != null) {
            throw error(frame, location, "xi:include: the xpointer attribute is not supported");
        }
        if (href == null || href.isBlank()) {
            throw error(frame, location, "xi:include: missing href attribute");
        }
        if (parse == null) {
            parse = "xml";
        }
        if (!"xml".equals(parse) && !"text".equals(parse)) {
            throw error(frame, location, "xi:include: invalid parse attribute '" + parse
                    + "'. Supported are 'xml' and 'text'");
        }

        Path file = resolve(frame, location, href);
        for (Frame f : stack) {
            if (f.file.equals(file)) {
                throw error(frame, location, "xi:include: recursive inclusion of " + file);
            }
        }
        // Also record missing files, so that a change in their presence can be detected
        includedFiles.add(file);
        if (!Files.isRegularFile(file)) {
            return resourceError(frame, location, fallback, "xi:include: file not found: " + file);
        }

        if ("text".equals(parse)) {
            Charset charset;
            try {
                charset = encoding == null ? Charset.forName("UTF-8") : Charset.forName(encoding);
            } catch (IllegalArgumentException e) {
                throw error(frame, location, "xi:include: unsupported encoding '" + encoding + "'");
            }
            String text;
            try {
                text = Files.readString(file, charset);
            } catch (IOException e) {
                return resourceError(frame, location, fallback,
                        "xi:include: cannot read " + file + ": " + e.getMessage());
            }
            eventFactory.setLocation(location);
            return eventFactory.createCharacters(text);
        } else {
            try {
                stack.push(openFrame(file, file.toString()));
            } catch (IOException e) {
                return resourceError(frame, location, fallback,
                        "xi:include: cannot read " + file + ": " + e.getMessage());
            }
            return null;
        }
    }

    /**
     * Handles a failure to load an included resource: if there is a fallback, its content is used instead, otherwise
     * an exception is thrown.
     */
    private XMLEvent resourceError(Frame frame, Location location, List<XMLEvent> fallback, String message)
            throws XMLStreamException {
        if (fallback == null) {
            throw error(frame, location, message);
        }
        stack.push(new Frame(frame.file, fallback.iterator()));
        return null;
    }

    private Path resolve(Frame frame, Location location, String href) throws XMLStreamException {
        try {
            if (URI_SCHEME.matcher(href).find()) {
                if (href.regionMatches(true, 0, "file:", 0, 5)) {
                    return Paths.get(new URI(href)).toAbsolutePath().normalize();
                }
                throw error(frame, location, "xi:include: only local files can be included, got '" + href + "'");
            }
            return frame.file.resolveSibling(href).toAbsolutePath().normalize();
        } catch (URISyntaxException | IllegalArgumentException e) {
            throw error(frame, location, "xi:include: invalid href '" + href + "': " + e.getMessage());
        }
    }

    private Frame openFrame(Path file, String systemId) throws IOException, XMLStreamException {
        InputStream in = new FileInputStream(file.toFile());
        try {
            XMLEventReader reader = inputFactory.createXMLEventReader(systemId, in);
            return new Frame(file, in, reader, stack.isEmpty() ? Kind.MAIN : Kind.INCLUDED);
        } catch (XMLStreamException | RuntimeException e) {
            in.close();
            throw e;
        }
    }

    private static String attributeValue(StartElement element, QName name) {
        Attribute att = element.getAttributeByName(name);
        return att == null ? null : att.getValue();
    }

    private static XMLStreamException error(Frame frame, Location location, String message) {
        return new XMLStreamException(frame.systemId() + ": " + message, location);
    }

    private enum Kind {
        /** the top-level document */
        MAIN,
        /** an included XML document */
        INCLUDED,
        /** the buffered content of an xi:fallback element */
        FALLBACK
    }

    private static class Frame {
        final Path file;
        final Kind kind;
        final InputStream in;
        final XMLEventReader reader;
        final Iterator<XMLEvent> buffered;
        int depth;

        Frame(Path file, InputStream in, XMLEventReader reader, Kind kind) {
            this.file = file;
            this.kind = kind;
            this.in = in;
            this.reader = reader;
            this.buffered = null;
        }

        /**
         * Frame replaying the content of a fallback element. The file is the one containing the fallback.
         */
        Frame(Path file, Iterator<XMLEvent> buffered) {
            this.file = file;
            this.kind = Kind.FALLBACK;
            this.in = null;
            this.reader = null;
            this.buffered = buffered;
        }

        boolean hasNext() {
            return reader != null ? reader.hasNext() : buffered.hasNext();
        }

        XMLEvent nextEvent() throws XMLStreamException {
            return reader != null ? reader.nextEvent() : buffered.next();
        }

        String systemId() {
            return file.toString();
        }

        void close() throws XMLStreamException {
            if (reader == null) {
                return;
            }
            try {
                reader.close();
            } finally {
                try {
                    in.close();
                } catch (IOException e) {
                    // ignore
                }
            }
        }
    }
}
