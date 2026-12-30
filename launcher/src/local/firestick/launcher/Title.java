package local.firestick.launcher;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** A show or movie, and which services have it. Never changed once shared, except for its links. */
final class Title {
  /** One app that has it. "how" is included, free, both (rent or buy), rent or buy. */
  static final class Choice {
    final String app, how;
    Choice(String app, String how) { this.app = app; this.how = how; }
    boolean costs() { return !how.equals("included") && !how.equals("free"); }
    String label() {
      switch (how) {
        case "included": return "Available";      // apps can't say whether they're paid for, so nothing more is claimed
        case "free": return "Free";
        case "both": return "Rent or buy";
        case "rent": return "Rent";
        default: return "Buy";
      }
    }
  }

  final String id, name;          // the id is tv-123 or movie-123, from TMDB
  private String plain;           // the name as search compares it
  String img, facts = "", about = "", wikidata;
  boolean obscure;                // hardly anyone has rated it, so a well-known title is a likelier guess
  boolean known;                  // whether "on" and "other" have been looked up
  final List<Choice> on = new ArrayList<>();
  final List<String> other = new ArrayList<>();
  final List<Choice> services = new ArrayList<>();   // every service that has it, by Titles.service, to match against whatever is installed
  Map<String, String> links = new HashMap<>();   // app id to the app's own page for this title

  Title(String id, String name) { this.id = id; this.name = name; }

  String plain() { return plain == null ? plain = Titles.plain(name) : plain; }
}
