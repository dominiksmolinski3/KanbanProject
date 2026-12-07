const NEW_PASSWORD = 'Cypress-Changed-Password-2!';

describe('Changing the password on the account page', () => {
  let member;

  const signIn = (password) => {
    cy.visit('/');
    cy.get('input[type="email"]').first().type(member.email);
    cy.get('input[type="password"]').first().type(password, { log: false });
    cy.contains('button', 'Sign In').click();
    cy.url({ timeout: 20000 }).should('include', '/board');
  };

  const submitChange = (current, next) => {
    cy.get('#account-current-password').type(current, { log: false });
    cy.get('#account-new-password').type(next, { log: false });
    cy.contains('button', 'Change password').click();
  };

  before(() => {
    cy.fixture('member-account').then((account) => {
      member = account;
    });
  });

  beforeEach(() => {
    cy.then(() => signIn(member.password));
    cy.visit('/account');
    cy.contains('h2', 'Password', { timeout: 15000 }).should('be.visible');
  });

  after(() => {
    // Runs even when a test failed halfway, so the shared member never keeps the new password.
    cy.request({
      method: 'POST',
      url: '/api/auth/login',
      body: { email: member.email, password: NEW_PASSWORD },
      failOnStatusCode: false,
    }).then((login) => {
      if (login.status !== 200) return;
      const headers = { Authorization: `Bearer ${login.body.token}` };
      cy.request({ url: '/api/users/me', headers }).then(({ body: me }) => {
        cy.request({
          method: 'PATCH',
          url: `/api/users/${me.id}/password`,
          headers,
          body: { currentPassword: NEW_PASSWORD, newPassword: member.password },
        }).its('status').should('equal', 204);
      });
    });
    // Every session ends on a password change, so the cached ones other specs reuse are dead.
    Cypress.session.clearAllSavedSessions();
  });

  it('keeps the user signed in and says so when the current password is wrong', () => {
    submitChange('not-the-current-password', NEW_PASSWORD);

    cy.contains('The current password is not correct.', { timeout: 10000 }).should('be.visible');
    cy.url().should('include', '/account');
    cy.window().its('localStorage.token').should('be.a', 'string');
  });

  it('rejects a new password under eight characters and stays signed in', () => {

    submitChange(member.password, 'short');

    cy.contains('Check the fields and try again.', { timeout: 10000 }).should('be.visible');
    cy.url().should('include', '/account');
    cy.window().its('localStorage.token').should('be.a', 'string');
  });

  it('signs out everywhere and accepts only the new password', () => {
    submitChange(member.password, NEW_PASSWORD);

    cy.contains('Password changed. Sign in again with the new one.').should('exist');
    cy.get('input[type="email"]', { timeout: 10000 }).should('be.visible');
    cy.window().its('localStorage.token').should('not.exist');

    cy.request({
      method: 'POST',
      url: '/api/auth/login',
      body: { email: member.email, password: member.password },
      failOnStatusCode: false,
    }).its('status').should('be.oneOf', [400, 401, 403]);

    cy.request('POST', '/api/auth/login', { email: member.email, password: NEW_PASSWORD })
      .its('status').should('equal', 200);
  });
});
