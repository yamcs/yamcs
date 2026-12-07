package org.yamcs.xtce;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * A header contains general information about the system or subsystem.
 * 
 * @author mu
 * 
 */
public class Header implements Serializable {

    private static final long serialVersionUID = 3L;
    private String            version          = null;
    private String            date             = null;
    private List<History> historyList = new ArrayList<>();
    // PIXXEL: AuthorSet and NoteSet of the XTCE header, each entry kept as written in the file.
    // A note is free text; the mission's MDB tooling writes one note per changed item (see the
    // server manual, Mission Database, "Header and changelog").
    private List<String> authorList = new ArrayList<>();
    private List<String> noteList = new ArrayList<>();


    public void setVersion(String version) {
        this.version = version;
    }

    public void setDate(String date) {
        this.date = date;
    }

    public String getVersion() {
        return version;
    }

    public String getDate() {
        return date;
    }
    
    public List<History> getHistoryList() {
        return historyList;
    }
    
    public void addHistory(History history) {
        this.historyList.add(history);
    }

    public List<String> getAuthorList() {
        return authorList;
    }

    public void addAuthor(String author) {
        this.authorList.add(author);
    }

    public List<String> getNoteList() {
        return noteList;
    }

    public void addNote(String note) {
        this.noteList.add(note);
    }
    
    @Override
    public String toString() {
        return "version: "+version+", date: "+date;
    }
}
