#include <gtk/gtk.h>
#include <sys/resource.h>
#include <errno.h>
#include "my_application.h"

int main(int argc, char** argv) {
  // Nie wichtiger als Spiele: eine geerbte erhöhte Priorität (z. B. nice -8 vom Starter) auf normal zurücksetzen.
  // Vor dem Start aller Threads -> alle späteren Threads erben das.
  errno = 0;
  const int prio = getpriority(PRIO_PROCESS, 0);
  if (errno == 0 && prio < 0) setpriority(PRIO_PROCESS, 0, 0);
  // Name in Taskleiste/Fensterliste: "Kobalt" statt com.example...
  g_set_prgname("kobalt");
  gdk_set_program_class("Kobalt");
  g_set_application_name("Kobalt");
  g_autoptr(MyApplication) app = my_application_new();
  return g_application_run(G_APPLICATION(app), argc, argv);
}
