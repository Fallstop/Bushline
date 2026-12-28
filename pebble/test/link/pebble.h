#pragma once
// The rest of the watch that the link needs, and those who ask over it: messages, timers and the connection. phone.c has them.
#include "../pebble.h"

typedef enum { APP_MSG_OK, APP_MSG_SEND_TIMEOUT, APP_MSG_SEND_REJECTED, APP_MSG_BUSY } AppMessageResult;
typedef union { uint8_t uint8; uint16_t uint16; uint8_t data[1]; } Value;
typedef struct { uint32_t key; uint16_t length; Value value[]; } Tuple;
typedef struct Message DictionaryIterator;
enum { MESSAGE_KEY_Type, MESSAGE_KEY_Body, MESSAGE_KEY_Room };
AppMessageResult app_message_outbox_begin(DictionaryIterator **out);
AppMessageResult app_message_outbox_send(void);
void dict_write_uint8(DictionaryIterator *out, uint32_t key, uint8_t v);
void dict_write_uint16(DictionaryIterator *out, uint32_t key, uint16_t v);
void dict_write_data(DictionaryIterator *out, uint32_t key, const uint8_t *data, int length);
Tuple *dict_find(DictionaryIterator *in, uint32_t key);
typedef void (*Received)(DictionaryIterator *, void *);
typedef void (*Failed)(DictionaryIterator *, AppMessageResult, void *);
void app_message_register_inbox_received(Received f);
void app_message_register_outbox_sent(Received f);
void app_message_register_outbox_failed(Failed f);
void app_message_deregister_callbacks(void);
void app_message_open(int in, int out);
int app_message_inbox_size_maximum(void);

typedef struct AppTimer AppTimer;
AppTimer *app_timer_register(uint32_t ms, void (*f)(void *), void *context);
bool app_timer_reschedule(AppTimer *t, uint32_t ms);
void app_timer_cancel(AppTimer *t);
// Each comes with a word to the wearer. phone_test.c has them.
void vibes_short_pulse(void);
void vibes_double_pulse(void);
time_t phone_time(void);
#define time(to) phone_time()
typedef struct { void (*pebblekit_connection_handler)(bool); } ConnectionHandlers;
void connection_service_subscribe(ConnectionHandlers h);
void connection_service_unsubscribe(void);
bool connection_service_peek_pebblekit_connection(void);

// As much of the screen as the lists and the look at a route name. screens.h has a stack of windows, and draws nothing.
typedef struct Window Window;
typedef struct Layer Layer;
typedef void *GFont, *ClickRecognizerRef;
typedef enum { GTextAlignmentLeft, GTextAlignmentCenter } GTextAlignment;
typedef enum { GTextOverflowModeWordWrap, GTextOverflowModeTrailingEllipsis } GTextOverflowMode;
typedef void (*LayerUpdateProc)(Layer *, GContext *);
typedef void (*ClickConfigProvider)(void *);
typedef void (*ClickHandler)(ClickRecognizerRef, void *);
typedef struct { void (*load)(Window *), (*appear)(Window *), (*disappear)(Window *), (*unload)(Window *); } WindowHandlers;
enum { BUTTON_ID_BACK, BUTTON_ID_UP, BUTTON_ID_SELECT, BUTTON_ID_DOWN, GCornerNone = 0, RESOURCE_ID_PRIORS = 1 };
Layer *window_get_root_layer(const Window *window);
void layer_mark_dirty(Layer *layer);
void window_destroy(Window *window);
bool window_stack_remove(Window *window, bool animated);
void window_single_click_subscribe(int button, ClickHandler f);
void graphics_context_set_fill_color(GContext *ctx, GColor colour);
void graphics_context_set_text_color(GContext *ctx, GColor colour);
void graphics_fill_rect(GContext *ctx, GRect box, int radius, int corners);
void graphics_draw_text(GContext *ctx, const char *text, GFont font, GRect box, GTextOverflowMode how, GTextAlignment align, void *more);
GSize graphics_text_layout_get_content_size(const char *text, GFont font, GRect box, GTextOverflowMode how, GTextAlignment align);
