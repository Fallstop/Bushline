#include "glance.h"
#include "app.h"
#include "common/labels.h"
#include "common/words.h"
#include "walk.h"

#define FRESH 300    // seconds a position is good enough to measure from
#define TRUE_FOR 1200  // how long a distance holds for one who walks on
#define NEAR 10000

typedef struct {
  char text[2][92];
  time_t until[2];  // 0: always
  int count;
} Lines;

static char *line(Lines *l, time_t until) {
  l->until[l->count] = until;
  return l->text[l->count++];
}

static void add(AppGlanceReloadSession *session, size_t limit, void *context) {
  const Lines *l = context;
  for (int i = 0; i < l->count; i++) {
    app_glance_add_slice(session, (AppGlanceSlice) {
      .layout = { .icon = APP_GLANCE_SLICE_DEFAULT_ICON, .subtitle_template_string = l->text[i] },
      .expiration_time = l->until[i],
    });
  }
}

void glance_leave(void) {
  // Each line shows until its time is up, and then the next.
  Lines *l = malloc(sizeof(Lines));
  if (!l) return;
  l->count = 0;
  char far[WORDS_ROOM];
  bool fresh = here_known() && here_age() < FRESH && g_here.fix.accuracy <= WALK_ROUGH;
  time_t soon = g_here.fix.time + TRUE_FOR;
  const Follow *f = walk_state();
  if (walk_recording()) {
    words_distance(far, sizeof far, track_metres(walk_track()));
    snprintf(line(l, 0), sizeof l->text[0], "Recording waits at %s", far);
  } else if (f && !f->arrived) {
    const RouteStop *stop = f->next_stop >= 0 ? &f->route->stops[f->next_stop] : NULL;
    if (fresh && f->state == FOLLOW_ON) {
      words_distance_coarse(far, sizeof far, stop ? f->next_metres : f->left);
      snprintf(line(l, soon), sizeof l->text[0], "%s to %s", far, stop && stop->kind != ROUTE_FINISH ? stop->name : "the finish");
    }
    snprintf(line(l, 0), sizeof l->text[0], "%s", f->route->name);
  } else if (fresh) {
    Label hut;
    uint32_t away = labels_near(g_here.fix.e, g_here.fix.n, 1 << LABEL_HUT, &hut);
    if (away < NEAR) {
      words_distance_coarse(far, sizeof far, away);
      snprintf(line(l, soon), sizeof l->text[0], "%s %s %s", hut.name, far, words_point(geo_bearing(hut.x - g_here.fix.e, hut.y - g_here.fix.n)));
    }
  }
  app_glance_reload(add, l);
  free(l);
}
