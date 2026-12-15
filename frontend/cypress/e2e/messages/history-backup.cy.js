const PIN = '246810';
const DATABASES = ['kanban-messaging-keys', 'kanban-messaging-archive'];

const dialog = () => cy.get('[role="dialog"]');
const panel = (options) => cy.contains('h2', 'Encrypted messages', options).closest('section', options);
const memberOrigin = () => Cypress.config('baseUrl').replace('localhost', '127.0.0.1');

const wipeThisBrowser = () => cy.window().then((win) => {
  Object.keys(win.localStorage).filter((key) => key.startsWith('kanban.historyBackup.'))
    .forEach((key) => win.localStorage.removeItem(key));
  return Promise.all(DATABASES.map((name) => new Promise((resolve) => {
    const request = win.indexedDB.deleteDatabase(name);
    request.onsuccess = resolve;
    request.onerror = resolve;
    request.onblocked = resolve;
  })));
});

const setUpMessaging = ({ account, pin }) => {
  cy.visit('/');
  cy.get('input[type="email"]').first().type(account.email);
  cy.get('input[type="password"]').first().type(account.password);
  cy.contains('button', 'Sign In').click();
  cy.url().should('include', '/board');
  cy.visit('/sessions');
  wipeThisBrowser();
  cy.reload();
  panel({ timeout: 15000 })
    .should(($panel) => expect($panel.text()).to.match(/Set up on this browser|Start over/)).then(($panel) => {
      const button = $panel.text().includes('Start over') ? 'Start over' : 'Set up on this browser';
      cy.wrap($panel).contains('button', button).click();
      dialog().contains('button', button).click();
    });
  dialog().find('#messaging-pin').type(pin);
  dialog().find('#messaging-pin-repeat').type(pin);
  dialog().contains('button', 'Finish setup').click();
  cy.get('[role="dialog"]', { timeout: 30000 }).should('not.exist');
  cy.contains('This browser is set up for encrypted messages.', { timeout: 15000 });
};

const backupIsGone = (token, attempts = 10) => cy
  .request({ url: '/api/crypto/status', headers: { Authorization: `Bearer ${token}` } })
  .then(({ body }) => {
    if (body.historyBackup) {
      expect(attempts, 'the server still holds the backup').to.be.greaterThan(0);
      cy.wait(500);
      backupIsGone(token, attempts - 1);
    }
  });

const say = (text) => {
  cy.get('textarea[aria-label="Message"]', { timeout: 30000 }).should('not.be.disabled').type(`${text}{enter}`);
  cy.contains('.message-row.is-mine .message-text', text, { timeout: 30000 });
};

describe('Message history backup', () => {
  it('a browser that starts from nothing restores the history from the encrypted backup, and turning it off deletes it', () => {
    const stamp = Date.now();
    const first = `Before the backup ${stamp}`;
    const second = `Also before ${stamp}`;

    cy.fixture('test-account').then((owner) => cy.fixture('member-account').then((member) => {
      setUpMessaging({ account: owner, pin: PIN });
      cy.origin(memberOrigin(), { args: { account: member, pin: PIN } }, ({ account, pin }) => {
        const memberDialog = () => cy.get('[role="dialog"]');
        cy.visit('/', { onBeforeLoad: (win) => win.localStorage.clear() });
        cy.clearCookies();
        cy.get('input[type="email"]').first().should('be.visible').and('not.be.disabled').type(account.email);
        cy.get('input[type="password"]').first().type(account.password);
        cy.contains('button', 'Sign In').click();
        cy.url().should('include', '/board');
        cy.visit('/sessions');
        cy.window().then((win) => Promise.all(['kanban-messaging-keys', 'kanban-messaging-archive'].map((name) =>
          new Promise((resolve) => {
            const request = win.indexedDB.deleteDatabase(name);
            request.onsuccess = resolve;
            request.onerror = resolve;
            request.onblocked = resolve;
          }))));
        cy.reload();
        cy.contains('h2', 'Encrypted messages', { timeout: 15000 }).closest('section')
          .should(($section) => expect($section.text()).to.match(/Set up on this browser|Start over/)).then(($section) => {
            const button = $section.text().includes('Start over') ? 'Start over' : 'Set up on this browser';
            cy.wrap($section).contains('button', button).click();
            memberDialog().contains('button', button).click();
          });
        memberDialog().find('#messaging-pin').type(pin);
        memberDialog().find('#messaging-pin-repeat').type(pin);
        memberDialog().contains('button', 'Finish setup').click();
        cy.get('[role="dialog"]', { timeout: 30000 }).should('not.exist');
        cy.contains('This browser is set up for encrypted messages.', { timeout: 15000 });
      });

      cy.visit('/messages');
      cy.contains('button', 'New').click();
      cy.get('[role="dialog"]').contains('label', member.username, { timeout: 15000 }).find('input').check();
      cy.get('[role="dialog"]').contains('button', 'Start').click();
      cy.get('[role="dialog"]').should('not.exist');
      say(first);
      say(second);

      cy.visit('/sessions');
      panel({ timeout: 15000 }).contains('button', 'Turn on history backup').click();
      panel().contains('History backup is on.', { timeout: 30000 });

      wipeThisBrowser();
      cy.reload();
      panel({ timeout: 15000 }).contains('button', 'Enter my PIN').click();
      dialog().find('#messaging-unlock-pin').type(PIN);
      dialog().contains('button', 'Unlock').click();
      cy.get('[role="dialog"]', { timeout: 30000 }).should('not.exist');
      cy.contains('This browser is set up for encrypted messages.', { timeout: 15000 });

      cy.visit('/messages');
      cy.contains('.conversation-row', member.username, { timeout: 30000 }).click();
      cy.contains('.message-text', first, { timeout: 30000 });
      cy.contains('.message-text', second);

      cy.visit('/sessions');
      panel({ timeout: 15000 }).contains('button', 'Turn off history backup', { timeout: 30000 }).click();
      panel().contains('button', 'Turn on history backup', { timeout: 30000 });
      cy.request('POST', '/api/auth/login', { email: owner.email, password: owner.password }).then(({ body }) => {
        backupIsGone(body.token);
      });
    }));
  });
});
