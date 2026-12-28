#include "ask.h"
#include "common/link.h"
#include "common/messages.h"
#include <pebble.h>

#define QUESTIONS 4
#define NO_PHONE_MS 8000
#define PATIENCE_MS 45000  // a route over the tracks takes the phone a while

typedef struct {
  uint8_t type;  // 0: free
  AskDone done;
  void *context;
  AppTimer *timer;
} Question;

static Question s_questions[QUESTIONS];

static void end(Question *q, const uint8_t *body, int length, const char *trouble) {
  Question was = *q;
  if (q->timer) app_timer_cancel(q->timer);
  if (q->type & BY_APP) link_forget(q->type);
  *q = (Question) { 0 };
  was.done(was.context, body, length, trouble);
}

static const char *no_word(void) { return link_state() == LINK_AWAY ? "This needs the phone" : "The phone did not answer"; }

static void no_answer(void *context) {
  Question *q = context;
  q->timer = NULL;
  link_forget(q->type);
  end(q, NULL, 0, no_word());
}

static void check_phone(void *context) {
  Question *q = context;
  if (link_state() == LINK_AWAY) no_answer(q);
  else q->timer = app_timer_register(PATIENCE_MS, no_answer, q);
}

void ask(uint8_t type, const void *body, int length, AskDone done, void *context) {
  Question *q = NULL;
  for (int i = 0; i < QUESTIONS; i++) {
    if (s_questions[i].type == type) q = &s_questions[i];
    else if (!s_questions[i].type && !q) q = &s_questions[i];
  }
  if (!q) {
    done(context, NULL, 0, "The phone is busy");
    return;
  }
  if (q->timer) app_timer_cancel(q->timer);
  *q = (Question) { type, done, context, app_timer_register(NO_PHONE_MS, check_phone, q) };
  link_send(type, body, length);
}

void ask_cancel(void *context) {
  for (int i = 0; i < QUESTIONS; i++) {
    Question *q = &s_questions[i];
    if (!q->type || q->context != context) continue;
    if (q->timer) app_timer_cancel(q->timer);
    link_forget(q->type);
    *q = (Question) { 0 };
  }
}

static const char *reason(uint8_t why) {
  static const char *const REASONS[] = {
    [SORRY_NO_PERMISSION] = "Location is off", [SORRY_NO_FIX] = "No position yet", [SORRY_NO_NETWORK] = "This needs a signal",
    [SORRY_NO_WAY] = "No track goes there", [SORRY_FAR] = "Over 40 km away", [SORRY_THERE] = "You are there",
    [SORRY_ON_PHONE] = "Do that on the phone",
  };
  if (why == SORRY_NO_ANSWER) return no_word();
  return why < ARRAY_LENGTH(REASONS) && REASONS[why] ? REASONS[why] : "Not found";
}

bool ask_take(uint8_t type, const uint8_t *body, int length) {
  bool sorry = (type & ~BY_APP) == TELL_SORRY;
  if (sorry && length < 2) return false;
  uint8_t wanted = (sorry ? body[0] : type & 0x3f) | (type & BY_APP);
  for (int i = 0; i < QUESTIONS; i++) {
    if (s_questions[i].type != wanted) continue;
    if (sorry) end(&s_questions[i], NULL, 0, reason(body[1]));
    else end(&s_questions[i], body, length, NULL);
    return true;
  }
  return false;
}
