// Optional browser regression suite: Node.js + Playwright + Chrome/Chromium.
// Salesforce is mocked; this never calls or changes a real org.
const { chromium } = require('playwright');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const html = fs.readFileSync(path.join(__dirname, '../src/main/resources/static/index.html'), 'utf8');
const origin = 'http://127.0.0.1:8787';
let passed = 0;
(async () => {
    const browser = await chromium.launch({ headless: true,
        ...(process.env.CHROME_PATH ? { executablePath: process.env.CHROME_PATH } : {}) });
    try {
        async function scenario(name, run, initialSignedIn = true) {
            const context = await browser.newContext();
            const page = await context.newPage();
            const pageErrors = [];
            page.on('pageerror', error => pageErrors.push(error.message));
            const state = { signedIn: initialSignedIn, calls: [], expired: false, fail: false,
                delayAccount: false, release: null, logoutBody: '', writes: [] };
            await page.route('**/*', async route => {
                const req = route.request(); const url = new URL(req.url());
                if (url.pathname === '/api/session') return route.fulfill({json: {
                    authenticated: state.signedIn, csrfToken: 'masked-test-csrf',
                    csrfHeaderName: 'X-CSRF-TOKEN', csrfParameterName: '_csrf' }});
                if (url.pathname === '/logout') {
                    state.logoutBody = req.postData(); state.signedIn = false;
                    return route.fulfill({status: 302, headers: {Location: '/?logout'}});
                }
                if (url.pathname.startsWith('/api/salesforce/records/')) {
                    state.calls.push(url.pathname + url.search);
                    if (state.fail) return route.abort('failed');
                    if (state.expired) return route.fulfill({status: 401, json: {code:'AUTHENTICATION_REQUIRED'}});
                    if (state.delayAccount && url.pathname.endsWith('/Account')) {
                        await new Promise(resolve => state.release = resolve);
                    }
                    if (req.method() !== 'GET') {
                        state.writes.push({method:req.method(), headers:req.headers(), body:req.postData()});
                        return route.fulfill(req.method() === 'POST'
                            ? {status:201,json:{id:'001000000000001AAA',success:true}} : {status:204,body:''});
                    }
                    const object = url.pathname.split('/').pop();
                    const offset = Number(url.searchParams.get('offset'));
                    const rows = Array.from({length:20}, (_,i) => ({
                        Id: String(offset+i).padStart(18,'0'), Name:`${object} ${offset+i}`,
                        FirstName:object,LastName:String(offset+i),Subject:`Subject ${i}` }));
                    return route.fulfill({json:{records:rows}}).catch(() => {});
                }
                return route.fulfill({contentType:'text/html',body:html});
            });
            try {
                await run(page, state);
                assert.deepEqual(pageErrors, []);
                passed++; console.log(`PASS ${name}`);
            } finally {
                state.release?.();
                await context.close();
            }
        }
        await scenario('signed-out landing never fetches protected records', async (page,state) => {
            await page.goto(origin);
            await page.locator('#loginButton').waitFor({state:'visible'});
            assert.equal(state.calls.length,0);
            assert.equal(await page.locator('#createButton').isDisabled(),true);
            assert.match(await page.locator('#status').textContent(),/Log in/);
        }, false);
        await scenario('signed-in load, create, edit, delete, and logout navigation', async (page,state) => {
            page.on('dialog', dialog => dialog.accept());
            await page.goto(origin);
            await page.waitForFunction(() => document.querySelector('#status').textContent === '20 record(s) loaded.');
            await page.click('#createButton');
            await page.fill('#field_Name','Browser test');
            await page.click('#saveButton');
            await page.waitForFunction(() => !document.querySelector('#recordDialog').open);
            await page.waitForFunction(() => document.querySelector('#status').textContent === '20 record(s) loaded.');
            await page.getByRole('button',{name:'Edit',exact:true}).first().click();
            await page.fill('#field_Name','Browser test updated');
            await page.click('#saveButton');
            await page.waitForFunction(() => !document.querySelector('#recordDialog').open);
            await page.waitForFunction(() => document.querySelector('#status').textContent === '20 record(s) loaded.');
            await page.getByRole('button',{name:'Delete',exact:true}).first().click();
            await page.waitForFunction(() => document.querySelector('#status').textContent === 'Record deleted successfully.');
            assert.deepEqual(state.writes.map(write=>write.method),['POST','PATCH','DELETE']);
            for (const write of state.writes) assert.equal(write.headers['x-csrf-token'],'masked-test-csrf');
            const callsBeforeLogout=state.calls.length;
            await page.click('#logoutButton');
            await page.waitForURL('**/?logout');
            await page.locator('#loginButton').waitFor({state:'visible'});
            assert.match(state.logoutBody, /_csrf=masked-test-csrf/);
            assert.equal(state.calls.length,callsBeforeLogout);
            assert.match(await page.locator('#status').textContent(),/not been deleted/);
        });
        await scenario('scroll loads next 20 records',async(page,state)=>{
            await page.goto(origin);
            await page.waitForFunction(() => document.querySelector('#status').textContent === '20 record(s) loaded.');
            await page.evaluate(()=>window.scrollTo(0,document.body.scrollHeight));
            await page.waitForFunction(()=>document.querySelector('#tableTitle').textContent.includes('(40 loaded)'));
            assert.ok(state.calls.some(url=>url.includes('offset=20')));
        });
        await scenario('old object response cannot overwrite the new object',async(page,state)=>{
            state.delayAccount=true;
            await page.goto(origin);
            await page.waitForFunction(()=>document.querySelector('#status').textContent === 'Loading records...');
            await page.selectOption('#objectSelect','Contact');
            await page.waitForFunction(()=>document.querySelector('#tableTitle').textContent === 'Contact Records (20 loaded)');
            state.release?.();
            await page.evaluate(()=>new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve))));
            assert.match(await page.locator('#tableBody').textContent(),/Contact/);
            assert.doesNotMatch(await page.locator('#tableBody').textContent(),/Account/);
        });
        await scenario('logout during a load cannot repopulate records',async(page,state)=>{
            state.delayAccount=true;
            await page.goto(origin);
            await page.waitForFunction(()=>document.querySelector('#status').textContent === 'Loading records...');
            await page.click('#logoutButton');
            await page.waitForURL('**/?logout');
            await page.locator('#loginButton').waitFor({state:'visible'});
            state.release?.();
            assert.match(await page.locator('#tableBody').textContent(),/Log in/);
            assert.equal(await page.locator('#createButton').isDisabled(),true);
        });
        await scenario('401 clears old records and offers login',async(page,state)=>{
            await page.goto(origin);
            await page.waitForFunction(()=>document.querySelector('#status').textContent === '20 record(s) loaded.');
            state.expired=true;
            await page.click('#loadButton');
            await page.locator('#loginButton').waitFor({state:'visible'});
            assert.match(await page.locator('#status').textContent(),/session has ended/);
            assert.doesNotMatch(await page.locator('#tableBody').textContent(),/Account 0/);
            assert.equal(await page.locator('#loadButton').isDisabled(),true);
        });
        await scenario('network failures have actionable copy',async(page,state)=>{
            state.fail=true;
            await page.goto(origin);
            await page.waitForFunction(()=>document.querySelector('#status').classList.contains('error'));
            assert.match(await page.locator('#status').textContent(),/Cannot reach the app/);
            assert.doesNotMatch(await page.locator('#status').textContent(),/Failed to fetch/);
        });
        console.log(`${passed} browser regression scenarios passed. All Salesforce responses mocked.`);
    } finally {await browser.close();}
})().catch(error=>{console.error(error);process.exitCode=1;});
