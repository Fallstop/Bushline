// An asymmetric test map and a fake CORS tile provider. No test file leaves this context.
import assert from 'node:assert/strict';

export async function checkPersonal({page,ready,wait,shot,mobile,link,btn,click}) {
  await page.goto(link);
  await ready();
  await click('Map layers');
  await click('Map key');
  await page.getByText('Straight section',{ exact:true }).waitFor();
  await page.getByText('Huts and campsites',{ exact:true }).scrollIntoViewIfNeeded();
  assert.ok(await page.locator('.key-row').evaluateAll(rows => rows.every(row => row.scrollWidth <= row.clientWidth+1)));
  await click('Back');
  await page.getByRole('heading',{ name:'Map layers' }).waitFor();
  await click('Close');
  const fixture = await page.evaluate(() => {
    const canvas = document.createElement('canvas');
    canvas.width = 900;
    canvas.height = 600;
    const g = canvas.getContext('2d');
    g.fillStyle = '#f7efd6';
    g.fillRect(0,0,900,600);
    g.lineWidth=3;
    g.strokeStyle='#286353';
    for (let x = 0; x<900; x+=100) for (let y=0; y<600; y+=100) g.strokeRect(x,y,100,100);
    g.fillStyle='#084638';
    g.font='bold 56px sans-serif';
    g.fillText('WAIKATO · GRID',80,110);
    g.strokeStyle='#2c80be';
    g.lineWidth=24;
    g.beginPath();
    g.moveTo(80,300);
    g.bezierCurveTo(480,50,570,520,890,240);
    g.stroke();
    g.fillRect(680,438,90,90);
    return { jpeg:canvas.toDataURL('image/jpeg').split(',')[1], png:canvas.toDataURL().split(',')[1] };
  });
  const sent = [];
  await page.route('https://example.test/**', route => {
    const req = route.request();
    sent.push({ url:req.url(),headers:req.headers() });
    return route.fulfill({status:200, contentType:'image/png', headers:{'Access-Control-Allow-Origin':'*'},body:Buffer.from(fixture.png,'base64')});
  });
  const entries = async () => page.evaluate(() => {
    const map = window.__map, layers = map.getStyle().layers;
    const ids = layers.map(l=>l.id);
    return layers.filter(l=>l.id.startsWith('personal-')).map(l => ({
      opacity:map.getPaintProperty(l.id,'raster-opacity'),
      geometry:map.getSource(l.id)?.coordinates,
      below:ids.indexOf(l.id) < ids.indexOf('doc-track'),
    }));
  });
  const count = n => page.waitForFunction(n => window.__map.getStyle().layers.filter(l=>l.id.startsWith('personal-')).length === n,n);
  const openLayers = async () => {
    await click('Map layers');
    await click(/Your layers/);
    await page.getByRole('heading',{name:'Your layers'}).waitFor();
  };
  await openLayers();
  await btn('Add image').waitFor();
  await page.getByLabel('Choose map image').setInputFiles({name:'Waikato grid.jpg',mimeType:'image/jpeg',buffer:Buffer.from(fixture.jpeg,'base64')});
  await page.getByRole('heading',{ name:'Align image' }).waitFor();
  const first = btn('Move top left corner');
  await first.waitFor();
  await count(1);
  await wait(630);
  await shot('align');
  const [before] = await entries();
  assert.ok(before.below);
  assert.equal(before.geometry.length,4);
  assert.equal(before.opacity,0.65);
  const box = await first.boundingBox();
  assert.ok(box.x>=0 && box.y>=50 && box.width>=44);
  assert.ok(await page.evaluate(() => [...document.querySelectorAll('.image-pin')].every(p => {
    const b = p.getBoundingClientRect();
    return document.elementFromPoint(b.x+b.width/2,b.y+b.height/2) === p;
  })));
  await first.press('Shift+ArrowRight');
  const [keyed] = await entries();
  assert.ok(keyed.geometry[0][0] > before.geometry[0][0]);
  const p = await btn('Move bottom right corner').boundingBox();
  if (mobile) {
    const session = await page.context().newCDPSession(page);
    const touch = async (type,x,y) => session.send('Input.dispatchTouchEvent',{ type, touchPoints:x==null ? [] : [{x,y}] });
    await touch('touchStart',p.x+23,p.y+23);
    await touch('touchMove',p.x+15,p.y+7);
    await touch('touchMove',p.x+4,p.y-11);
    await touch('touchEnd');
    await session.detach();
    assert.notDeepEqual((await entries())[0].geometry[2],before.geometry[2]);
  } else {
    await page.mouse.move(p.x+23,p.y+23);
    await page.mouse.down();
    await page.mouse.move(p.x+6,p.y-10,{steps:5});
    await page.mouse.up();
    assert.notDeepEqual((await entries())[0].geometry[2],before.geometry[2]);
  }
  await page.getByRole('slider',{name:'Opacity'}).press('ArrowRight');
  if (mobile) await click('Details');
  await page.getByLabel('Layer name').fill('Wairakei grid');
  await click('Enter coordinates');
  const point = page.getByLabel('Top right',{exact:true});
  const [x,y] = keyed.geometry[1];
  await point.fill('0,0');
  assert.ok(await btn('Apply corner').isDisabled());
  await point.fill((y+0.0003).toFixed(7)+', '+x.toFixed(7));
  await click('Apply corner');
  const [placed] = await entries();
  assert.equal(placed.opacity,0.66);
  assert.ok(Math.abs(placed.geometry[1][1]-y-0.0003)<1e-6);
  await click('Save');
  await btn('Show area').waitFor();
  await shot('personal');
  assert.equal(sent.length,0);
  await page.reload();
  await ready();
  await count(1);
  assert.deepEqual(await entries(),[placed]);
  await page.evaluate(() => window.__map.jumpTo({center:[174.79,-41.28],zoom:14}));
  await count(0);
  await openLayers();
  await click('Show area');
  await count(1);
  assert.deepEqual(await entries(),[placed]);
  if (mobile) await click('Expand or collapse the panel');
  await click('Add tiles');
  await page.getByLabel('Tile URL').fill('http://example.test/{z}/{x}/{y}');
  await click('Add and show');
  await page.getByText(/Use an HTTPS/).waitFor();
  assert.equal(sent.length,0);
  await page.getByLabel('Tile URL').fill('https://example.test/maps/{z}/{x}/{y}.png');
  await page.getByLabel('Layer name').fill('Trail tiles');
  await page.getByLabel('Map credit').fill('Grid survey');
  assert.equal(sent.length,0);
  await click('Add and show');
  await count(2);
  await page.waitForFunction(() => document.querySelector('.credit')?.textContent.includes('Grid survey'));
  assert.ok(sent.length && sent.every(r => /maps\/\d+\/\d+\/\d+\.png$/.test(r.url) && !r.headers.referer && !r.headers.cookie));
  assert.ok((await entries()).every(row=>row.below));
  await page.getByRole('switch',{name:/Trail tiles/}).click();
  await count(1);
  await click('Back');
  await page.getByRole('radio',{name:'OSM'}).click();
  await page.getByRole('radio',{name:/Vector/}).click();
  await count(1);
  await ready();
  const [top,own,doc] = await page.evaluate(() => {
    const ids = window.__map.getLayersOrder();
    return [ids.indexOf('topo-vector'),ids.findIndex(id=>id.startsWith('personal-')),ids.indexOf('doc-track')];
  });
  console.log('layer order', {top,own,doc});
  assert.ok(top >= 0 && top < own && own < doc);
  await click(/Your layers/);
  page.on('dialog', d=>d.accept());
  await btn('Delete').first().click();
  await page.getByRole('switch',{name:/Trail tiles/}).waitFor({state:'detached'});
  await click('Delete');
  await count(0);
  await page.reload();
  await ready();
  assert.deepEqual(await entries(),[]);
  const empty = await page.evaluate(() => new Promise(resolve => {
    const req = indexedDB.open('bushline-library');
    req.onsuccess = () => {
      const db = req.result;
      const count = db.transaction('images').objectStore('images').count();
      count.onsuccess = () => { db.close(); resolve(count.result); };
    };
  }));
  assert.equal(empty,0);
  console.log('PASS local layer placement, lifetime and cleanup, '+sent.length+' anonymous test tile requests');
}
