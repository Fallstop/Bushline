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
