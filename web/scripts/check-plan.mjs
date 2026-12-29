import assert from 'node:assert/strict';

/** Planning from a place: the one button, which end it is, the other end, and the ways out. */
export async function checkPlan({page,ready,link,click,btn,shot,add,mobile}) {
  const errors = page.getByRole('alert');
  const title = () => page.locator('.plan-head h1').innerText();
  const next = () => page.locator('.plan-next').innerText();
  const titled = text => page.waitForFunction(t => document.querySelector('.plan-head h1')?.innerText === t,text);
  const heading = name => page.getByRole('heading',{name,exact:true}).first().waitFor();
  const depth = n => page.waitForFunction(n => history.state?.bushlineStep?.[1] === n,n);
  const drawn = () => page.waitForFunction(() => document.querySelector('button.save-plan')?.disabled === false);
  const points = async () => {
    if (mobile && await page.locator('.sheet-body.collapsed').count()) await click('Route options');
    const names = await page.locator('.planner .row:has(.node-num) .row-title').allTextContents();
    if (mobile) await click('Route options');
    return names;
  };
  const tapMap = async (x,y) => {
    if (mobile) await page.touchscreen.tap(x,y);
    else await page.mouse.click(x+500,y);
  };
  const search = page.getByLabel('Search places, DOC tracks, huts and campsites');
  const place = async (query,name) => {
    await search.fill(query);
    await search.press('Enter');
    await heading(name);
  };
  const pin = '-38.6239,176.0691', other = '-38.685,176.07032';

  await page.goto(link);
  await ready();
  await place(`geo:${pin}?q=${pin}(Wairakei gate)`,'Wairakei gate');
  assert.equal(await btn('Plan to here').count(),0);
  assert.equal(await btn('Plan from here').count(),1);
  await click('Plan from here');
  await titled('From Wairakei gate');
  assert.equal(await next(),'Tap the next point');
  assert.equal(await btn('From').getAttribute('aria-pressed'),'true');
  await shot('plan-from');

  // Closing goes back to the place, and leaves nothing to resume or to be asked about.
  await click('Close plan');
  await heading('Wairakei gate');
  await depth(1);
  assert.equal(await btn('Add to draft').count(),0);
  await click('Plan from here');
  await titled('From Wairakei gate');
  await click('To');
  await titled('To Wairakei gate');
  assert.equal(await next(),'Tap the start');
  await shot('plan-to');

  // The browser's own buttons keep the end too.
  await page.goBack();
  await heading('Wairakei gate');
  await page.goForward();
  await titled('To Wairakei gate');
  console.log('PASS one button, both ends, closing and history');

  // The same place cannot be both ends.
  await click('Find a point');
  await heading('Choose a start');
  const field = page.getByLabel('Search for a route point');
  await field.fill(pin);
  await field.press('Enter');
  await errors.filter({hasText:'Choose a different start.'}).waitFor();
  await titled('To Wairakei gate');

  // The start goes in front, Undo gives the end back and Redo stops at a switch.
  await add(other);
  await drawn();
  assert.match(await title(),/km$/);
  assert.equal((await points()).at(-1),'Wairakei gate');
  await shot('plan-to-routed');
  await click('Undo');
  await titled('To Wairakei gate');
  assert.equal(await btn('Redo').isDisabled(),false);
  await click('From');
  await titled('From Wairakei gate');
  assert.equal(await btn('Redo').isDisabled(),true);
  await add(other);
  await drawn();
  assert.equal((await points())[0],'Wairakei gate');
  console.log('PASS start in front, Undo and Redo keep the end');

  // Two points are worth keeping: closing goes to the map with a draft, and a new plan asks first.
  await click('Close and keep draft');
  await btn('Resume route').waitFor();
  await depth(0);
  await place(other,'Dropped pin');
  await btn('Add to draft').waitFor();
  let asked = '';
  page.once('dialog',d => { asked = d.message(); void d.dismiss(); });
  await click('Plan from here');
  assert.match(asked,/Replace your unfinished route/);
  await heading('Dropped pin');
  page.once('dialog',d => d.accept());
  await click('Plan from here');
  await titled('From dropped pin');

  // A tap brings the other end into view when the plan was begun from a place.
  await page.evaluate(() => window.__map.jumpTo({center:[176.0691,-38.6239],zoom:14}));
  await tapMap(200,240);
  await drawn();
  await page.waitForFunction(() => {
    const map = window.__map, p = map.project([176.07032,-38.685]);
    return !map.isMoving() && p.x > 0 && p.y > 0 && p.x < innerWidth && p.y < innerHeight;
  });
  await click('Undo');
  await titled('From dropped pin');
  await click('Close plan');
  await heading('Dropped pin');
  await click('Close');
  await depth(0);

  // A plan drawn by hand leaves the map under the finger.
  await click('Plan a route');
  await page.evaluate(() => window.__map.jumpTo({center:[176.07,-38.684],zoom:14}));
  await tapMap(200,240);
  await titled('From point 1');
  const camera = () => page.evaluate(() => [...window.__map.getCenter().toArray(),window.__map.getZoom()]);
  const before = await camera();
  await tapMap(150,330);
  await drawn();
  assert.deepEqual(await camera(),before);
  await click('Undo');
  await titled('From point 1');
  assert.equal(await btn('Discard draft').count(),0);
  await click('Close plan');
  await btn('Plan a route').waitFor();
  console.log('PASS keeping, replacing and what the map shows');

  // Reloading keeps the end. The visitor's position is the other end, and then not offered twice.
  await place(pin,'Dropped pin');
  await click('Plan from here');
  await click('To');
  await page.reload();
  await ready();
  await click('Resume route');
  await titled('To point 1');
  await page.context().setGeolocation({latitude:-38.685,longitude:176.07032,accuracy:8});
  await page.context().grantPermissions(['geolocation']);
  await click(/Find my location/);
  const mine = page.getByRole('button',{name:/My location.*8 m/i});
  await mine.waitFor();
  await shot('plan-position');
  await click(/My location.*8 m/i);
  await drawn();
  assert.equal((await points())[0],'My location');
  await shot('plan-directions');
  await page.locator('.planner').waitFor();
  await click('Undo');
  await titled('To point 1');
  await click('Close plan');
  await click('Plan a route');
  await click('Find a point');
  await click(/My location.*8 m/i);
  await titled('From my location');
  assert.equal(await mine.count(),0);
  await click('Find a point');
  await page.getByText('Choose on the map').waitFor();
  assert.equal(await mine.count(),0);
  await click('Back');
  await click('Close plan');
  await btn('Plan a route').waitFor();
  console.log('PASS the position as the other end, once');

  // Closing a page above a lone point is not closing the plan. The ways out all leave Forward the same point.
  await place(`geo:${pin}?q=${pin}(Wairakei gate)`,'Wairakei gate');
  await click('Plan from here');
  await click('To');
  await click('Map layers');
  await heading('Map layers');
  await click('Close');
  await click('Resume route');
  await titled('To Wairakei gate');
  await click('Close plan');
  await place(`geo:${pin}?q=${pin}(Wairakei gate)`,'Wairakei gate');
  await click('Plan from here');
  await click('To');
  if (mobile) await click('Route options');
  await page.getByRole('switch',{name:/Follow paths/}).click();
  if (mobile) await click('Route options');
  await click('Close plan');
  await heading('Wairakei gate');
  await page.goForward();
  await titled('To Wairakei gate');
  assert.equal(await page.getByRole('switch',{name:/Follow paths/}).getAttribute('aria-checked'),'false');
  // A new route from the draft goes above the place, so no second plan is left behind it.
  await add(other);
  await drawn();
  await page.goBack();
  await heading('Wairakei gate');
  await click('Add to draft');
  await page.locator('.planner').waitFor();
  await depth(2);
  page.once('dialog',d => d.accept());
  if (mobile) await click('Route options');
  await click('Discard draft');
  await depth(0);
  console.log('PASS ways out and back in');

  // The hut that a route starts at is also one of its stops.
  await search.fill('Mueller Hut');
  await page.locator('.sheet-body button.row').filter({hasText:'Mueller Hut'}).first().click();
  await heading('Mueller Hut');
  await click('Plan from here');
  await titled('From Mueller Hut');
  await add('-43.7185,170.0935');
  await drawn();
  const length = await title();
  if (mobile) await click('Route options');
  await page.locator('.planner section').filter({hasText:'Huts and campsites'}).locator('button.row',{hasText:'Mueller Hut'}).first().click();
  await heading('Mueller Hut');
  await page.goBack();
  await drawn();
  assert.equal(await title(),length);
  if (mobile && await page.locator('.sheet-body.collapsed').count()) await click('Route options');
  page.once('dialog',d => d.accept());
  await click('Discard draft');
  console.log('PASS a stop at the start');

  // A saved route takes the plan's place, and Forward has nothing left to open above it.
  await place(`geo:${pin}?q=${pin}(Wairakei gate)`,'Wairakei gate');
  await btn('Plan from here').dblclick();
  await page.waitForTimeout(300);
  if (!mobile) await titled('From Wairakei gate');
  while (mobile && !await btn('Undo').isDisabled()) await click('Undo');
  await titled('From Wairakei gate');
  await add(other);
  await drawn();
  await click('Save');
  await click('Save to Library');
  await btn('Edit route').waitFor();
  await page.goForward().catch(() => {});
  await page.waitForTimeout(200);
  await btn('Edit route').waitFor();
  await depth(2);
  await click('Close');
  await depth(0);
  console.log('PASS a double click, and Forward after saving');

  // Undo and Redo stay where they are, so pressing them again never lands on From or To.
  const at = async name => { const b = await btn(name).boundingBox(); return Math.round(b.y); };
  for (const opened of mobile ? [false,true] : [false]) {
    if (opened) await page.setViewportSize({width:390,height:664});
    await click('Plan a route');
    await page.evaluate(() => window.__map.jumpTo({center:[176.07,-38.684],zoom:14}));
    for (const [x,y] of [[120,150],[200,210],[150,270]]) { await tapMap(x,y); await page.waitForTimeout(200); }
    await drawn();
    if (opened) await click('Route options');
    await page.waitForTimeout(300);
    const [undo,redo] = [await at('Undo'),await at('Redo')];
    await click('Undo');
    await click('Undo');
    await titled('From point 1');
    await page.waitForTimeout(300);
    assert.deepEqual([await at('Undo'),await at('Redo')],[undo,redo],opened ? 'opened' : 'tucked away');
    await click('Close plan');
    await btn('Plan a route').waitFor();
  }
  console.log('PASS steady Undo and Redo');
}
