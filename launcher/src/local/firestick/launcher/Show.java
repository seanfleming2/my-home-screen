package local.firestick.launcher;

/** Something an app can open: a show, a movie or a live channel. */
final class Show {
  final String title;
  String face;      // words drawn on the card when there is no picture
  String img;       // picture file name
  String id;        // tv-123 or movie-123 from TMDB, when it's known
  String link;      // the app's own page for it, or null to just open the app
  boolean ask;      // the card that asks to read the TV listings

  // Only for a live channel
  String channel;   // its name. The title is the program that's on, or the channel again when that isn't known
  String label;     // its name as shown, with the network after a local station's own name
  String logo;      // file name of its logo, if there is one
  String tune;      // the stick's own address for it, for when the link doesn't work
  long until;       // when the program ends, or 0
  boolean guess;    // the end isn't really known

  /** What it's hidden by. A channel stays hidden whatever is on. */
  String key() { return channel != null ? channel : title; }

  Show(String title) { this.title = title; }
}
