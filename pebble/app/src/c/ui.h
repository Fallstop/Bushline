#pragma once
#include "common/ink.h"
#include <pebble.h>

// How the app looks: black ink on white paper, ruled lines, one face.
// Rules for its words: no dashes, no "about", nothing the reader did not need.

extern GFont g_fonts[5];
#define g_big g_fonts[0]   // 38: the one figure a screen is for. Figures and units only
#define g_head g_fonts[1]  // 24: titles
#define g_bold g_fonts[2]  // 18
#define g_body g_fonts[3]  // 18
#define g_mono g_fonts[4]  // 13: labels over and under figures
extern Glyphs *g_glyphs[3];  // for ink_text, over the map
#define g_plain g_glyphs[0]
#define g_strong g_glyphs[1]
#define g_clock g_glyphs[2]

#define COLOUR_WARN GColorBulgarianRose        // words of warning
#define COLOUR_MARK GColorDarkCandyAppleRed    // the instrument's own red: headings, recording
#define COLOUR_ROUTE GColorIndigo
#define COLOUR_HERE GColorBlue
#define COLOUR_GOOD GColorDarkGreen

void ui_open(void);
void ui_close(void);

// Opens a screen that draws itself, starting with ui_paper: it has no background of its own.
// Its `appear` runs before this returns.
Window *ui_screen(LayerUpdateProc draw, ClickConfigProvider clicks, WindowHandlers handlers);
void ui_paper(GContext *ctx);

// One line of text in a box, cut with an ellipsis if it is too long. `y` is the top of the capitals.
void ui_line(GContext *ctx, GFont font, const char *text, int x, int y, int width, GTextAlignment align, GColor colour);
// The same in the middle of the disc, as wide as it is there.
void ui_middle(GContext *ctx, GFont font, const char *text, int y, GColor colour);
// g_bold, or the narrower g_body for text that would not fit in `width`.
GFont ui_fit(const char *text, int width);
// A line one pixel high.
void ui_rule(GContext *ctx, int x, int y, int width, GColor colour);
// How wide the disc is at a row, and its first pixel there, `inset` in from the rim.
int ui_chord(int y, int inset, int *left);

// A figure with its label over it.
typedef struct {
  const char *label, *figure;
} Readout;
#define READOUTS_HIGH 42
// A ruled row of them, `y` its top edge, parted by upright lines and as wide as the disc is there.
void ui_readouts(GContext *ctx, int y, const Readout *readouts, int count, GColor ink);

// A screen of text to scroll, under a title.
void text_push(const char *title, const char *text);

// A list on its own screen. Rows are asked for as they are drawn.
typedef struct {
  char title[64];
  char note[64];   // under the title, or empty
  bool warn;       // the note is a warning
} ListRow;

typedef struct {
  const char *title;   // over the first row, or NULL
  int (*count)(void *context);
  void (*row)(void *context, int index, ListRow *row);
  void (*pick)(void *context, int index);
  void (*closed)(void *context);  // may be NULL
  // What to say when there are no rows.
  const char *(*empty)(void *context);
  // Both may be NULL. A height of 0 is the usual one, and a row not drawn is drawn the usual way.
  int (*height)(void *context, int index, bool on);
  bool (*draw)(void *context, int index, GContext *ctx, GRect box, bool on);
} ListSource;

typedef struct List List;
List *list_push(const ListSource *source, void *context);
void list_reload(List *list);
void list_top(List *list);  // back to its first row
Window *list_window(List *list);
