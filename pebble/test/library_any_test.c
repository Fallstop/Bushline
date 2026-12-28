// Lists made at random for the app's places.c beside a phone with a Library (link/library.h): whoever answers first,
// the two become one by the rule, and the row that was chosen is still that.
#include "link/library.h"

static int s_seed;
static void any_lists(void) {
  srand(s_seed);
  static char names[80][12];
  int n = 0, theirs = rand() % 32, rest = rand() % 6;
  uint32_t id = 100000;
  for (int i = 0; i < theirs && s_library.count < 30; i++, n++) {
    bool walk = rand() % 3;
    id -= 10;
    sprintf(names[n], "%s%d", walk ? "w" : "r", (int)id);
    if (walk && rand() % 4 == 0) add(&s_script, KIND_RECORDED, id, "twice");
    if (walk && rand() % 8 == 0) add(&s_script, KIND_RECORDED, id + 5 - rand() % 2 * 10000, "");
    add(&s_library, walk ? KIND_RECORDED : KIND_ROUTE, id, names[n]);
  }
  for (int i = 0; i < rest; i++) add(&s_script, rand() % 4 ? KIND_RECORDED : KIND_ROUTE, 90000 + rand() % 12000 * 10 + 3, "");
  // The script's own order: its routes, and then its walks, the newest first.
  for (int i = 0; i < s_script.count; i++) {
    for (int j = i; j; j--) {
      Kept *a = &s_script.has[j - 1], *b = &s_script.has[j], was = *a;
      if (a->kind == b->kind ? a->id >= b->id || a->kind == KIND_ROUTE : a->kind == KIND_ROUTE) break;
      *a = *b, *b = was;
    }
  }
  char want[4000] = "";
  for (int i = 0; i < s_script.count; i++) {
    if (!s_script.has[i].name[0]) sprintf(names[n], "s%d", (int)s_script.has[i].id), s_script.has[i].name = names[n++];
  }
  // By the rule: the script's routes, and then under each of Bushline's walks, and over all, the script's walks that
  // are older than it but newer than its next walk.
  int count = 0;
  for (int i = -1; i < s_library.count; i++) {
    const Kept *at = i < 0 ? NULL : &s_library.has[i];
    if (at && count++ < 30) strcat(strcat(want, at->name), "; ");
    if (at && at->kind != KIND_RECORDED) continue;
    uint32_t below = 0;
    for (int k = i + 1; k < s_library.count && !below; k++) below = s_library.has[k].kind == KIND_RECORDED ? s_library.has[k].id : 0;
    for (int kind = at ? KIND_RECORDED : KIND_ROUTE; kind <= KIND_RECORDED; kind++) {
      for (int k = 0; k < s_script.count; k++) {
        const Kept *own = &s_script.has[k];
        if (own->kind != kind || (kind == KIND_RECORDED && ((at && own->id >= at->id) || own->id <= below)) || !strcmp(own->name, "twice")) continue;
        if (count++ < 30) strcat(strcat(want, own->name), "; ");
      }
    }
  }
  want[strlen(want) ? strlen(want) - 2 : 0] = 0;
  begin(true);
  g_script.answer = rand() % 500;
  g_app.answer = rand() % 500;
  routes_push();
  run(rand() % 600);
  int down = s_stack[0]->rows ? rand() % s_stack[0]->rows : 0;
  for (int i = 0; i < down; i++) press(BUTTON_ID_DOWN);
  char on[20] = "", got[4000];
  seen();
  const char *mark = strchr(s_drawn, '>');
  if (mark) sscanf(mark + 1, "%19[^;]", on);
  run(2000);
  seen();
  mark = strchr(s_drawn, '>');
  if (on[0] && mark && strcmp(on, "twice") && strstr(want, on)) CHECK(!strncmp(mark + 1, on, strlen(on)), "%d: %s was chosen, and then %.12s", s_seed, on, mark + 1);
  char *to = got;
  for (const char *c = s_drawn; *c; c++) if (*c != '>') *to++ = *c;
  *to = 0;
  if (want[0]) CHECK(!strcmp(got, want), "%d: %s\n  not %s", s_seed, got, want);
  else READS(got, "Save a route in Bushline on the phone");
}

int main(void) {
  g_free = 1 << 24;
  s_left = mmap(NULL, KEYS * sizeof *s_left, PROT_READ | PROT_WRITE, MAP_SHARED | MAP_ANONYMOUS, -1, 0);
  for (s_seed = 1; s_seed <= 500; s_seed++) opens(any_lists);
  return DONE();
}
