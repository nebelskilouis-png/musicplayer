#include "my_application.h"

#include <flutter_linux/flutter_linux.h>

#include "flutter/generated_plugin_registrant.h"

struct _MyApplication {
  GtkApplication parent_instance;
  char** dart_entrypoint_arguments;
};

G_DEFINE_TYPE(MyApplication, my_application, GTK_TYPE_APPLICATION)

// ---------- Fensterposition merken (gleicher Bildschirm, gleiche Größe beim nächsten Start) ----------

static gchar* window_state_path() {
  return g_build_filename(g_get_user_config_dir(), "kobalt", "window.ini", nullptr);
}

static void save_window_state(GtkWindow* window) {
  GdkWindow* gdk_window = gtk_widget_get_window(GTK_WIDGET(window));
  if (gdk_window == nullptr) return;
  g_autoptr(GKeyFile) kf = g_key_file_new();
  g_autofree gchar* path = window_state_path();
  g_key_file_load_from_file(kf, path, G_KEY_FILE_NONE, nullptr);
  const gboolean maximized = gtk_window_is_maximized(window);
  if (!maximized) {
    gint x, y, w, h;
    gtk_window_get_position(window, &x, &y);
    gtk_window_get_size(window, &w, &h);
    g_key_file_set_integer(kf, "window", "x", x);
    g_key_file_set_integer(kf, "window", "y", y);
    g_key_file_set_integer(kf, "window", "width", w);
    g_key_file_set_integer(kf, "window", "height", h);
  }
  GdkMonitor* monitor = gdk_display_get_monitor_at_window(gdk_window_get_display(gdk_window), gdk_window);
  if (monitor != nullptr) {
    GdkRectangle geo;
    gdk_monitor_get_geometry(monitor, &geo);
    g_key_file_set_integer(kf, "window", "monitor_x", geo.x);
    g_key_file_set_integer(kf, "window", "monitor_y", geo.y);
  }
  g_key_file_set_boolean(kf, "window", "maximized", maximized);
  g_autofree gchar* dir = g_path_get_dirname(path);
  g_mkdir_with_parents(dir, 0755);
  g_key_file_save_to_file(kf, path, nullptr);
}

static guint save_source_id = 0;

static gboolean save_timeout_cb(gpointer data) {
  save_source_id = 0;
  save_window_state(GTK_WINDOW(data));
  return G_SOURCE_REMOVE;
}

// Nach Verschieben/Größe ändern kurz warten, dann speichern
static gboolean window_changed_cb(GtkWidget* widget, GdkEvent* event, gpointer data) {
  if (save_source_id != 0) g_source_remove(save_source_id);
  save_source_id = g_timeout_add(600, save_timeout_cb, widget);
  return FALSE;
}

static gboolean window_delete_cb(GtkWidget* widget, GdkEvent* event, gpointer data) {
  save_window_state(GTK_WINDOW(widget));
  return FALSE;
}

// Liegt der Punkt auf einem angeschlossenen Bildschirm?
static gboolean point_on_monitor(gint x, gint y) {
  GdkDisplay* display = gdk_display_get_default();
  if (display == nullptr) return FALSE;
  const int n = gdk_display_get_n_monitors(display);
  for (int i = 0; i < n; i++) {
    GdkRectangle geo;
    gdk_monitor_get_geometry(gdk_display_get_monitor(display, i), &geo);
    if (x >= geo.x && x < geo.x + geo.width && y >= geo.y && y < geo.y + geo.height) return TRUE;
  }
  return FALSE;
}

static void restore_window_state(GtkWindow* window) {
  g_autoptr(GKeyFile) kf = g_key_file_new();
  g_autofree gchar* path = window_state_path();
  if (!g_key_file_load_from_file(kf, path, G_KEY_FILE_NONE, nullptr)) return;
  if (g_key_file_has_key(kf, "window", "width", nullptr)) {
    const gint w = g_key_file_get_integer(kf, "window", "width", nullptr);
    const gint h = g_key_file_get_integer(kf, "window", "height", nullptr);
    if (w >= 400 && h >= 300) gtk_window_resize(window, w, h);
  }
  const gboolean maximized = g_key_file_get_boolean(kf, "window", "maximized", nullptr);
  if (maximized && g_key_file_has_key(kf, "window", "monitor_x", nullptr)) {
    // auf den richtigen Bildschirm schieben, dann maximieren
    const gint mx = g_key_file_get_integer(kf, "window", "monitor_x", nullptr);
    const gint my = g_key_file_get_integer(kf, "window", "monitor_y", nullptr);
    if (point_on_monitor(mx + 60, my + 60)) gtk_window_move(window, mx + 60, my + 60);
  } else if (g_key_file_has_key(kf, "window", "x", nullptr)) {
    const gint x = g_key_file_get_integer(kf, "window", "x", nullptr);
    const gint y = g_key_file_get_integer(kf, "window", "y", nullptr);
    if (point_on_monitor(x + 40, y + 40)) gtk_window_move(window, x, y);
  }
  if (maximized) gtk_window_maximize(window);
}

// Called when first Flutter frame received.
static void first_frame_cb(MyApplication* self, FlView* view) {
  gtk_widget_show(gtk_widget_get_toplevel(GTK_WIDGET(view)));
}

// Implements GApplication::activate.
static void my_application_activate(GApplication* application) {
  MyApplication* self = MY_APPLICATION(application);

  // Kobalt läuft schon (z.B. per Autostart) -> vorhandenes Fenster nach vorne statt zweitem Fenster.
  // Zwei Kobalt-Prozesse würden sich sonst die Verbindung zum Handy teilen und das Steuern stören.
  GList* windows = gtk_application_get_windows(GTK_APPLICATION(application));
  if (windows != nullptr) {
    gtk_window_present(GTK_WINDOW(windows->data));
    return;
  }

  GtkWindow* window =
      GTK_WINDOW(gtk_application_window_new(GTK_APPLICATION(application)));
  gtk_window_set_default_size(window, 1360, 860);
  gtk_widget_set_size_request(GTK_WIDGET(window), 900, 600);
  gtk_window_set_icon_name(window, "kobalt");

  // If you want to use a header bar, uncomment the following lines.
  // Header bars are commonly used in GNOME based desktop environments and
  // allow additional widgets to be added to the title bar.
  // See https://docs.gtk.org/gtk3/class.HeaderBar.html
  // GtkHeaderBar* header_bar = GTK_HEADER_BAR(gtk_header_bar_new());
  // gtk_widget_show(GTK_WIDGET(header_bar));
  // gtk_header_bar_set_show_close_button(header_bar, TRUE);
  // gtk_window_set_titlebar(window, GTK_WIDGET(header_bar));

  gtk_window_set_title(window, "Kobalt");

  // letzte Position / Bildschirm / Größe wiederherstellen und Änderungen merken
  restore_window_state(window);
  g_signal_connect(window, "configure-event", G_CALLBACK(window_changed_cb), nullptr);
  g_signal_connect(window, "window-state-event", G_CALLBACK(window_changed_cb), nullptr);
  g_signal_connect(window, "delete-event", G_CALLBACK(window_delete_cb), nullptr);

  g_autoptr(FlDartProject) project = fl_dart_project_new();
  fl_dart_project_set_dart_entrypoint_arguments(
      project, self->dart_entrypoint_arguments);

  FlView* view = fl_view_new(project);
  GdkRGBA background_color;
  // Background defaults to black, override it here if necessary, e.g. #00000000
  // for transparent.
  gdk_rgba_parse(&background_color, "#000000");
  fl_view_set_background_color(view, &background_color);
  gtk_widget_show(GTK_WIDGET(view));
  gtk_container_add(GTK_CONTAINER(window), GTK_WIDGET(view));

  // Show the window when Flutter renders.
  // Requires the view to be realized so we can start rendering.
  g_signal_connect_swapped(view, "first-frame", G_CALLBACK(first_frame_cb),
                           self);
  gtk_widget_realize(GTK_WIDGET(view));

  fl_register_plugins(FL_PLUGIN_REGISTRY(view));

  gtk_widget_grab_focus(GTK_WIDGET(view));
}

// Implements GApplication::local_command_line.
static gboolean my_application_local_command_line(GApplication* application,
                                                  gchar*** arguments,
                                                  int* exit_status) {
  MyApplication* self = MY_APPLICATION(application);
  // Strip out the first argument as it is the binary name.
  self->dart_entrypoint_arguments = g_strdupv(*arguments + 1);

  g_autoptr(GError) error = nullptr;
  if (!g_application_register(application, nullptr, &error)) {
    g_warning("Failed to register: %s", error->message);
    *exit_status = 1;
    return TRUE;
  }

  g_application_activate(application);
  *exit_status = 0;

  return TRUE;
}

// Implements GApplication::startup.
static void my_application_startup(GApplication* application) {
  // MyApplication* self = MY_APPLICATION(object);

  // Perform any actions required at application startup.

  G_APPLICATION_CLASS(my_application_parent_class)->startup(application);
}

// Implements GApplication::shutdown.
static void my_application_shutdown(GApplication* application) {
  // MyApplication* self = MY_APPLICATION(object);

  // Perform any actions required at application shutdown.

  G_APPLICATION_CLASS(my_application_parent_class)->shutdown(application);
}

// Implements GObject::dispose.
static void my_application_dispose(GObject* object) {
  MyApplication* self = MY_APPLICATION(object);
  g_clear_pointer(&self->dart_entrypoint_arguments, g_strfreev);
  G_OBJECT_CLASS(my_application_parent_class)->dispose(object);
}

static void my_application_class_init(MyApplicationClass* klass) {
  G_APPLICATION_CLASS(klass)->activate = my_application_activate;
  G_APPLICATION_CLASS(klass)->local_command_line =
      my_application_local_command_line;
  G_APPLICATION_CLASS(klass)->startup = my_application_startup;
  G_APPLICATION_CLASS(klass)->shutdown = my_application_shutdown;
  G_OBJECT_CLASS(klass)->dispose = my_application_dispose;
}

static void my_application_init(MyApplication* self) {}

MyApplication* my_application_new() {
  // Set the program name to the application ID, which helps various systems
  // like GTK and desktop environments map this running application to its
  // corresponding .desktop file. This ensures better integration by allowing
  // the application to be recognized beyond its binary name.
  // Name kommt aus main.cc ("kobalt"/"Kobalt") – nicht mit der App-ID überschreiben,
  // sonst steht in der Taskleiste "com.example.musicplayer"

  // Nur einmal starten – außer im Testmodus (KOBALT_BIND: zwei Instanzen auf einem Rechner)
  const GApplicationFlags flags =
      g_getenv("KOBALT_BIND") != nullptr ? G_APPLICATION_NON_UNIQUE : G_APPLICATION_DEFAULT_FLAGS;
  return MY_APPLICATION(g_object_new(my_application_get_type(),
                                     "application-id", APPLICATION_ID, "flags", flags, nullptr));
}
