#include "app.h"
#include "places.h"
#include "ui.h"

// Saying what to look for: aloud, or by the letters a word of it starts with.

#define HEARD 40
#define LETTERS 3  // enough to look with

static struct {
  List *list;
  char typed[HEARD + 1];
  int count;
} s_spell;

static void heard(DictationSession *session, DictationSessionStatus status, char *text, void *context) {
  if (status == DictationSessionStatusSuccess && text && text[0]) found_push(text, "", false);
  // With no signal, or speech turned off, saying it again would be no better.
  else if (status == DictationSessionStatusFailureConnectivityError || status == DictationSessionStatusFailureDisabled) find_spell("");
  else found_push("", status == DictationSessionStatusFailureNoSpeechDetected ? "Heard nothing" : "Find a place", false);
  // It holds 4 KB that the map wants. The system waits for this to return.
  dictation_session_destroy(session);
}

void find_place(void) {
  DictationSession *session = dictation_session_create(HEARD, heard, NULL);
  if (session) {
    // The list of what was found shows well enough what was heard.
    dictation_session_enable_confirmation(session, false);
    // The system's own word on a failure would have one try again.
    dictation_session_enable_error_dialogs(session, false);
    if (dictation_session_start(session) == DictationSessionStatusSuccess) return;
    dictation_session_destroy(session);
  }
  find_spell("");
}

static int count(void *context) { return 26; }

// Each row is what the word would then start with.
static void row(void *context, int i, ListRow *row) {
  snprintf(row->title, sizeof row->title, "%s%c", s_spell.typed, s_spell.count ? 'a' + i : 'A' + i);
}

static void pick(void *context, int i) {
  s_spell.typed[s_spell.count] = (s_spell.count ? 'a' : 'A') + i;
  s_spell.typed[++s_spell.count] = 0;
  if (s_spell.count >= LETTERS) {
    found_push(s_spell.typed, "", true);
    s_spell.count--;  // for another last letter, on the way back
  } else {
    list_choose(s_spell.list, 0);
  }
  s_spell.typed[s_spell.count] = 0;
  list_reload(s_spell.list);
}

static void closed(void *context) { s_spell.list = NULL; }

void find_spell(const char *begun) {
  static ListSource SOURCE = { .title = "First three letters", .count = count, .row = row, .pick = pick, .closed = closed };
  if (s_spell.list) window_stack_remove(list_window(s_spell.list), false);
  snprintf(s_spell.typed, HEARD, "%s", begun);
  s_spell.count = strlen(s_spell.typed);
  SOURCE.title = s_spell.count ? "Next letter" : "First three letters";
  s_spell.list = list_push(&SOURCE, NULL);
}
