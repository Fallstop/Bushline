#include "ui.h"
#include "app.h"

GFont g_fonts[5];
Glyphs *g_glyphs[3];

void ui_open(void) {
  static const uint8_t FONTS[] = { RESOURCE_ID_BIG_38, RESOURCE_ID_HEAD_24, RESOURCE_ID_BOLD_18, RESOURCE_ID_BODY_18, RESOURCE_ID_MONO_13 };
  static const uint8_t GLYPHS[] = { RESOURCE_ID_PLAIN, RESOURCE_ID_STRONG, RESOURCE_ID_CLOCK };
  for (int i = 0; i < 5; i++) g_fonts[i] = fonts_load_custom_font(resource_get_handle(FONTS[i]));
  for (int i = 0; i < 3; i++) g_glyphs[i] = glyphs_load(GLYPHS[i]);
}

void ui_close(void) {
  for (int i = 0; i < 5; i++) fonts_unload_custom_font(g_fonts[i]);
  for (int i = 0; i < 3; i++) free(g_glyphs[i]);
}

Window *ui_screen(LayerUpdateProc draw, ClickConfigProvider clicks, WindowHandlers handlers) {
  Window *window = window_create();
  window_set_click_config_provider(window, clicks);
  window_set_window_handlers(window, handlers);
  layer_set_update_proc(window_get_root_layer(window), draw);
  window_stack_push(window, true);
  return window;
}

void ui_paper(GContext *ctx) {
  graphics_context_set_fill_color(ctx, GColorWhite);
  graphics_fill_rect(ctx, GRect(0, 0, SCREEN, SCREEN), 0, GCornerNone);
}

// From the top of a line of text to the top of its capitals.
static int above(GFont font) { return font == g_big ? 11 : font == g_head ? 7 : font == g_mono ? 4 : 5; }

void ui_line(GContext *ctx, GFont font, const char *text, int x, int y, int width, GTextAlignment align, GColor colour) {
  int height = font == g_big ? 50 : font == g_head ? 32 : 24;
  graphics_context_set_text_color(ctx, colour);
  graphics_draw_text(ctx, text, font, GRect(x, y - above(font), width, height), GTextOverflowModeTrailingEllipsis, align, NULL);
}

void ui_rule(GContext *ctx, int x, int y, int width, GColor colour) {
  graphics_context_set_fill_color(ctx, colour);
  graphics_fill_rect(ctx, GRect(x, y, width, 1), 0, GCornerNone);
}

int ui_chord(int y, int inset, int *left) {
  int from = 0, to = SCREEN;
  if (y < 0) y = 0;
  if (y >= SCREEN) y = SCREEN - 1;
  ink_span(y, &from, &to);
  *left = from + inset;
  return to - from - 2 * inset;
}

void ui_middle(GContext *ctx, GFont font, const char *text, int y, GColor colour) {
  int left, width = ui_chord(y > MIDDLE ? y + 14 : y, 6, &left);
  ui_line(ctx, font, text, left, y, width, GTextAlignmentCenter, colour);
}

GFont ui_fit(const char *text, int width) {
  GSize size = graphics_text_layout_get_content_size(text, g_bold, GRect(0, 0, 2 * SCREEN, 24), GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft);
  return size.w <= width ? g_bold : g_body;
}

void ui_readouts(GContext *ctx, int y, const Readout *readouts, int count, GColor ink) {
  int left, width = ui_chord(y < MIDDLE ? y + 4 : y + READOUTS_HIGH - 4, 8, &left);
  ui_rule(ctx, left, y, width, ink);
  ui_rule(ctx, left, y + READOUTS_HIGH, width, ink);
  for (int i = 0; i < count; i++) {
    int x = left + width * i / count, w = width / count;
    if (i) graphics_fill_rect(ctx, GRect(x, y, 1, READOUTS_HIGH), 0, GCornerNone);
    ui_line(ctx, g_mono, readouts[i].label, x + 3, y + 5, w - 6, GTextAlignmentCenter, ink);
    ui_line(ctx, g_head, readouts[i].figure, x + 3, y + 20, w - 6, GTextAlignmentCenter, ink);
  }
}

struct List {
  Window *window;
  MenuLayer *menu;
  const ListSource *source;
  void *context;
};

static uint16_t rows(MenuLayer *menu, uint16_t section, void *context) {
  List *list = context;
  int n = list->source->count(list->context);
  return n ? n : 1;
}

static int16_t height(MenuLayer *menu, MenuIndex *index, void *context) {
  List *list = context;
  bool on = menu_layer_is_index_selected(menu, index);
  int own = list->source->height && list->source->count(list->context) ? list->source->height(list->context, index->row, on) : 0;
  return own ? own : on ? 74 : 46;
}

static int16_t header_height(MenuLayer *menu, uint16_t section, void *context) {
  List *list = context;
  return list->source->title ? 34 : 0;
}

static void draw_header(GContext *ctx, const Layer *cell, uint16_t section, void *context) {
  List *list = context;
  GRect b = layer_get_bounds(cell);
  ui_line(ctx, g_mono, list->source->title, 0, 14, b.size.w, GTextAlignmentCenter, GColorBlack);
}

static void draw_row(GContext *ctx, const Layer *cell, MenuIndex *index, void *context) {
  List *list = context;
  GRect b = layer_get_bounds(cell);
  if (!list->source->count(list->context)) {
    graphics_context_set_text_color(ctx, menu_cell_layer_is_highlighted(cell) ? GColorWhite : GColorBlack);
    graphics_draw_text(ctx, list->source->empty(list->context), g_bold, GRect(24, 12, b.size.w - 48, b.size.h - 12), GTextOverflowModeWordWrap, GTextAlignmentCenter, NULL);
    return;
  }
  bool on = menu_cell_layer_is_highlighted(cell);
  if (list->source->draw && list->source->draw(list->context, index->row, ctx, b, on)) return;
  ListRow row = { .title = "" };
  list->source->row(list->context, index->row, &row);
  GColor ink = on ? GColorWhite : GColorBlack;
  if (on) {
    bool note = row.note[0];
    ui_line(ctx, g_head, row.title, 14, note ? 14 : 28, b.size.w - 28, GTextAlignmentCenter, ink);
    if (note) ui_line(ctx, row.warn ? g_bold : g_body, row.note, 14, 44, b.size.w - 28, GTextAlignmentCenter, ink);
  } else {
    ui_line(ctx, g_bold, row.title, 34, 17, b.size.w - 68, GTextAlignmentCenter, row.warn ? COLOUR_WARN : ink);
  }
}

static void pick(MenuLayer *menu, MenuIndex *index, void *context) {
  List *list = context;
  app_poke();
  if (list->source->count(list->context)) list->source->pick(list->context, index->row);
}

// From either end it goes round to the other, but not while the button is held.
static void step(ClickRecognizerRef ref, void *context) {
  List *list = context;
  int last = rows(list->menu, 0, list) - 1, to = menu_layer_get_selected_index(list->menu).row + (click_recognizer_get_button_id(ref) == BUTTON_ID_UP ? -1 : 1);
  if (to < 0 || to > last) {
    if (click_recognizer_is_repeating(ref)) return;
    to = to < 0 ? last : 0;
  }
  menu_layer_set_selected_index(list->menu, MenuIndex(0, to), MenuRowAlignCenter, true);
}

static void on_select(ClickRecognizerRef ref, void *context) {
  List *list = context;
  MenuIndex index = menu_layer_get_selected_index(list->menu);
  pick(list->menu, &index, list);
}

static void clicks(void *context) {
  window_single_repeating_click_subscribe(BUTTON_ID_UP, 100, step);
  window_single_repeating_click_subscribe(BUTTON_ID_DOWN, 100, step);
  window_single_click_subscribe(BUTTON_ID_SELECT, on_select);
}

static void load(Window *window) {
  List *list = window_get_user_data(window);
  Layer *root = window_get_root_layer(window);
  list->menu = menu_layer_create(layer_get_bounds(root));
  menu_layer_set_callbacks(list->menu, list, (MenuLayerCallbacks) {
    .get_num_rows = rows,
    .get_cell_height = height,
    .get_header_height = header_height,
    .draw_header = draw_header,
    .draw_row = draw_row,
    .select_click = pick,
  });
  menu_layer_set_highlight_colors(list->menu, GColorBlack, GColorWhite);
  window_set_click_config_provider_with_context(window, clicks, list);
  layer_add_child(root, menu_layer_get_layer(list->menu));
}

static void unload(Window *window) {
  List *list = window_get_user_data(window);
  if (list->source->closed) list->source->closed(list->context);
  menu_layer_destroy(list->menu);
  window_destroy(window);
  free(list);
}

List *list_push(const ListSource *source, void *context) {
  List *list = malloc(sizeof(List));
  if (!list) return NULL;
  *list = (List) { .window = window_create(), .source = source, .context = context };
  window_set_user_data(list->window, list);
  window_set_window_handlers(list->window, (WindowHandlers) { .load = load, .unload = unload });
  window_stack_push(list->window, true);
  return list;
}

void list_reload(List *list) {
  if (list->menu) menu_layer_reload_data(list->menu);
}

void list_choose(List *list, int row) {
  if (list->menu) menu_layer_set_selected_index(list->menu, MenuIndex(0, row), MenuRowAlignCenter, false);
}

Window *list_window(List *list) { return list->window; }

typedef struct {
  Window *window;
  ScrollLayer *scroll;
  TextLayer *title, *text;
} Text;

static void text_load(Window *window) {
  Text *t = window_get_user_data(window);
  Layer *root = window_get_root_layer(window);
  GRect all = layer_get_bounds(root);
  t->scroll = scroll_layer_create(all);
  scroll_layer_set_click_config_onto_window(t->scroll, window);
  scroll_layer_set_shadow_hidden(t->scroll, true);
  layer_add_child(root, scroll_layer_get_layer(t->scroll));
  int title_high = graphics_text_layout_get_content_size(text_layer_get_text(t->title), g_head, GRect(0, 0, 180, 120), GTextOverflowModeWordWrap, GTextAlignmentCenter).h;
  layer_set_frame(text_layer_get_layer(t->title), GRect(40, 32, 180, title_high + 8));
  int high = graphics_text_layout_get_content_size(text_layer_get_text(t->text), g_body, GRect(0, 0, 200, 4000), GTextOverflowModeWordWrap, GTextAlignmentCenter).h;
  layer_set_frame(text_layer_get_layer(t->text), GRect(30, 44 + title_high, 200, high + 8));
  scroll_layer_set_content_size(t->scroll, GSize(all.size.w, title_high + high + 120));
  scroll_layer_add_child(t->scroll, text_layer_get_layer(t->title));
  scroll_layer_add_child(t->scroll, text_layer_get_layer(t->text));
}

static void text_unload(Window *window) {
  Text *t = window_get_user_data(window);
  free((char *)text_layer_get_text(t->title));
  text_layer_destroy(t->title);
  text_layer_destroy(t->text);
  scroll_layer_destroy(t->scroll);
  window_destroy(window);
  free(t);
}

void text_push(const char *title, const char *text) {
  // One piece of memory for both.
  char *kept = malloc(strlen(title) + strlen(text) + 2);
  Text *t = kept ? malloc(sizeof(Text)) : NULL;
  if (!t) {
    free(kept);
    return;
  }
  char *body = kept + strlen(title) + 1;
  strcpy(kept, title);
  strcpy(body, text);
  *t = (Text) { .window = window_create(), .title = text_layer_create(GRectZero), .text = text_layer_create(GRectZero) };
  text_layer_set_text(t->title, kept);
  text_layer_set_font(t->title, g_head);
  text_layer_set_text(t->text, body);
  text_layer_set_font(t->text, g_body);
  text_layer_set_text_alignment(t->title, GTextAlignmentCenter);
  text_layer_set_text_alignment(t->text, GTextAlignmentCenter);
  window_set_user_data(t->window, t);
  window_set_window_handlers(t->window, (WindowHandlers) { .load = text_load, .unload = text_unload });
  window_stack_push(t->window, true);
}
