package local.firestick.launcher;

import java.util.ArrayList;
import java.util.List;

/** An app on the stick. Apps with shows can have their own row. */
final class App {
  final String id, name, pkg;
  final int color, ink;
  final String service;                   // how the listings name it, for an app this launcher has no rules for. Otherwise null
  final String plain;                     // the name as search compares it
  boolean canBeRow;
  String icon;                            // bundled logo, or null to use the installed app's own icon
  List<Show> shows = new ArrayList<>();

  App(String id, String name, String pkg, int color, int ink) {
    this.id = id; this.name = name; this.pkg = pkg; this.color = color; this.ink = ink;
    plain = Titles.plain(name);
    service = id.contains(".") ? Titles.service(name) : null;     // only those have a package name as their id
  }
}
