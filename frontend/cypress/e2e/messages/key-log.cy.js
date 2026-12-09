const PIN = '246810';
const DATABASES = ['kanban-messaging-keys', 'kanban-messaging-archive'];

const dialog = () => cy.get('[role="dialog"]');
const panel = (options) => cy.contains('h2', 'Encrypted messages', options).closest('section', options);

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


const signedHeaders = () => cy.getAllLocalStorage({ log: false }).then((all) => {
  const stored = all[new URL(Cypress.config('baseUrl')).origin] || {};
  expect(stored.token, 'a signed-in session to call the API with').to.be.a('string');
  return { Authorization: `Bearer ${stored.token}` };
});

const untilEveryEntryIsUnderTheHead = (headers, userId, attempts = 14) =>
  cy.request({ url: `/api/crypto/users/${userId}/key-log?after=0`, headers }).then(({ body: entries }) =>
    cy.request({ url: '/api/crypto/log/head', headers, failOnStatusCode: false }).then(({ status, body: head }) => {
      const covered = status === 200 && entries.length > 0
        && entries.every((entry) => entry.inclusion && entry.treeSize === head.treeSize);
      if (covered) return cy.wrap({ entries, head });
      expect(attempts, 'attempts left for the key log to publish a head').to.be.greaterThan(0);
      cy.wait(10000);
      return untilEveryEntryIsUnderTheHead(headers, userId, attempts - 1);
    }));

describe('Key log head', () => {
  it('publishes a signed head that covers the entries of a freshly set up account', () => {
    cy.fixture('test-account').then((owner) => {
      setUpMessaging({ account: owner, pin: PIN });
      signedHeaders().then((headers) => {
        cy.request({ url: '/api/users/me', headers }).its('body.id').then((userId) => {
          untilEveryEntryIsUnderTheHead(headers, userId).then(({ entries, head }) => {
            expect(head.treeSize).to.be.at.least(entries.length);
            expect(head.signature).to.be.a('string').and.not.be.empty;
            expect(head.signatureMlDsa).to.be.a('string').and.not.be.empty;
            entries.forEach((entry) => expect(entry.leafIndex).to.be.lessThan(head.treeSize));
            cy.request({ url: '/api/crypto/log/keys', headers }).its('body')
              .should((keys) => expect(keys.map((key) => key.keyId)).to.include(head.keyId));
            cy.request({ url: `/api/crypto/log/consistency?from=1&to=${head.treeSize}`, headers })
              .its('body.proof').should('be.an', 'array');
          });
        });
      });
      cy.visit('/messages');
      cy.contains('h1, h2', /messages/i, { timeout: 15000 });
      cy.contains('The server\'s list of contact keys no longer fits').should('not.exist');
    });
  });
});
