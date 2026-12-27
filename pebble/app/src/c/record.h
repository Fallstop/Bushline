#pragma once

// The end of a recorded walk, and the places marked.

void record_end(void);    // what was walked, and whether to end, throw away or carry on
void marks_push(void);    // the places marked, and what can be done with one
void record_tell(void);   // tells the phone what the recording is doing
