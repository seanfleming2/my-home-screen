package local.firestick.launcher;

/** Every gap on screen is one of these, in pixels of the 1920 by 1080 canvas. The prototype's --s8 to --s96 are the same. */
final class Space {
  static final int
      XS = 8,       // between keys
      S = 16,       // inside a group: a picture and its name, one round button and the next
      M = 24,       // between groups in a list, a heading and what it heads, padding inside a row
      L = 32,       // between the small app buttons, and around their row
      XL = 48,      // between cards and between rows of them, so the selected one has room to grow, above a new section, from the top of the screen
      XXL = 64,     // between two different things side by side, above a new section that follows cards
      EDGE = 96;    // the margin at the left and right of the screen, and of the side panel
  static final int ROUND = 64, ROW = 72;    // the size of a round button, and the height of a row in the side panel
  private Space() { }
}
