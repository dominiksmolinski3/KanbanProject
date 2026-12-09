const stamp = Date.now();
const account = {
  username: `Register ${stamp}`,
  email: `register-${stamp}@example.test`,
  password: 'Correct-horse-9',
};

const fillRegistration = () => {
  cy.visit('/');
  cy.get('.tabs > :nth-child(2)').click();
  cy.get('#register-username').type(account.username);
  cy.get('#register-email').type(account.email);
  cy.get('#register-password').type(account.password);
  cy.get('#register-confirm').type(account.password);
  cy.get('button[type="submit"]').click();
  cy.contains('h2', 'Verify Account', { timeout: 15000 }).should('be.visible');
};

describe('Registering an account', () => {
  it('asks for the mailed code, refuses a wrong one, and signs in with the right one', () => {
    fillRegistration();

    cy.get('input[placeholder="Verification Code"]').type('000000');
    cy.get('button[type="submit"]').click();
    cy.contains('Verification failed').should('be.visible');
    cy.url().should('not.include', '/board');

    cy.task('mailedCode', { email: account.email }).then((code) => {
      cy.get('input[placeholder="Verification Code"]').clear().type(code);
    });
    cy.get('button[type="submit"]').click();
    cy.url({ timeout: 15000 }).should('include', '/board');
  });

  it('keeps an address that already has an account from learning it did', () => {
    cy.fixture('test-account').then((existing) => {
      cy.visit('/');
      cy.get('.tabs > :nth-child(2)').click();
      cy.get('#register-username').type('Someone Else');
      cy.get('#register-email').type(existing.email);
      cy.get('#register-password').type(account.password);
      cy.get('#register-confirm').type(account.password);
      cy.get('button[type="submit"]').click();
      cy.contains('h2', 'Verify Account', { timeout: 15000 }).should('be.visible');
    });
  });

  it('refuses a password confirmation that differs', () => {
    cy.visit('/');
    cy.get('.tabs > :nth-child(2)').click();
    cy.get('#register-username').type('Mismatch');
    cy.get('#register-email').type(`mismatch-${stamp}@example.test`);
    cy.get('#register-password').type(account.password);
    cy.get('#register-confirm').type(`${account.password}x`);
    cy.get('button[type="submit"]').click();
    cy.contains('Passwords do not match').should('be.visible');
    cy.contains('h2', 'Verify Account').should('not.exist');
  });
});
