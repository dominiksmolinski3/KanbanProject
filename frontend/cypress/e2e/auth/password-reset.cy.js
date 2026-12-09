const stamp = Date.now();
const account = {
  username: `Reset ${stamp}`,
  email: `reset-${stamp}@example.test`,
  password: 'Original-pass-1',
};
const NEW_PASSWORD = 'Replacement-pass-2';

describe('Resetting a forgotten password', () => {
  before(() => {
    cy.request('POST', '/api/auth/signup', { ...account, locale: 'en' });
    cy.task('mailedCode', { email: account.email }).then((verificationCode) => {
      cy.request('POST', '/api/auth/verify', { email: account.email, verificationCode, password: account.password });
    });
  });

  it('mails a code that sets a new password, and only the new one signs in afterwards', () => {
    cy.task('lastMailId', account.email).as('before');
    cy.visit('/');
    cy.contains('Forgot your password?').click();
    cy.get('input[type="email"]').first().type(account.email);
    cy.contains('button', 'Send Reset Code').click();
    cy.contains('Enter the reset code sent to your email', { timeout: 15000 }).should('be.visible');

    cy.get('input[placeholder="Reset Code"]').type('000000');
    cy.get('input[placeholder="New Password"]').type(NEW_PASSWORD);
    cy.contains('button', 'Set New Password').click();
    cy.contains('Could not reset the password').should('be.visible');

    cy.get('@before').then((after) => cy.task('mailedCode', { email: account.email, after })).then((code) => {
      cy.get('input[placeholder="Reset Code"]').clear().type(code);
    });
    cy.contains('button', 'Set New Password').click();
    cy.contains('Password changed. You can sign in with it now.').should('be.visible');

    cy.get('input[type="email"]').first().should('have.value', account.email);
    cy.get('input[type="password"]').first().type(account.password);
    cy.contains('button', 'Sign In').click();
    cy.url().should('not.include', '/board');

    cy.get('input[type="password"]').first().clear().type(NEW_PASSWORD);
    cy.contains('button', 'Sign In').click();
    cy.url({ timeout: 15000 }).should('include', '/board');
  });
});
