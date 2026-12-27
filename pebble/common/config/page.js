// The page's side of the talk with the phone script: common/phone/page.ts.
const get = (id) => document.getElementById(id);
const LOST = 'The watch app did not answer. Close this page and open it again.';

async function ask(op, more) {
  const answer = await Pebble.sendMessage('pkjs', { op, ...more });
  if (answer && 'ok' in answer) return answer.ok;
  throw Error(answer && answer.sorry || LOST);
}

function say(words, wrong, place = get('said')) {
  place.textContent = words;
  place.classList.toggle('wrong', !!wrong);
}

/** Calls `begin` once the phone script is up. Old web views bring `Pebble` after the page. */
function whenReady(begin) {
  const late = setTimeout(() => say(LOST, true), 12000);
  const listen = () => {
    if (!window.Pebble || !Pebble.addEventListener) return setTimeout(listen, 100);
    let begun = false;
    Pebble.addEventListener('ready', ({ target }) => {
      if (target !== 'pkjs' || begun) return;
      begun = true;
      clearTimeout(late);
      say('');
      begin().catch((error) => say(error.message, true));
    });
  };
  listen();
}
