const signIn = (account) => {
  cy.get('#login-email', { timeout: 15000 }).should('be.visible').and('not.be.disabled').clear();
  cy.get('#login-email').type(account.email);
  cy.get('#login-password').clear();
  cy.get('#login-password').type(account.password);
  cy.contains('button', 'Sign In').click();
};

describe('Deleting an account', () => {
  it('asks for the password, then signs out and the account can no longer sign in', () => {
    cy.fixture('leaver-account').then((leaver) => {
      cy.visit('/', { onBeforeLoad: (win) => win.localStorage.clear() });
      cy.clearCookies();
      signIn(leaver);
      cy.url().should('include', '/board');

      cy.visit('/users');
      cy.contains('#usersList li', leaver.username, { timeout: 15000 })
        .find('button[aria-label="Delete user"]').click();
      cy.get('[role="dialog"]').within(() => {
        cy.contains('This cannot be undone.');
        cy.get('#delete-account-password').type('not-the-password');
        cy.contains('button', 'Delete user').click();
      });
      cy.get('.Toastify__toast--error', { timeout: 15000 }).should('be.visible');
      cy.get('[role="dialog"]').should('exist');
      cy.url().should('include', '/users');

      cy.get('#delete-account-password').clear().type(leaver.password);
      cy.get('[role="dialog"]').contains('button', 'Delete user').click();

      cy.location('pathname', { timeout: 15000 }).should('eq', '/');
      cy.window().its('localStorage').invoke('getItem', 'token').should('be.null');
      cy.get('#login-email', { timeout: 15000 }).should('be.visible').and('not.be.disabled');

      signIn(leaver);
      cy.get('.error-message', { timeout: 15000 }).should('be.visible');
      cy.url().should('not.include', '/board');
    });
  });
});
