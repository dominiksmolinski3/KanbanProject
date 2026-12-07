afterEach(() => {
  cy.resetBoard();
});

const openActivity = () => {
  cy.get('a[href="/activity"]').first().click();
  cy.get('[data-testid="activity-feed"]').should('be.visible');
};

describe('Board activity', () => {
  it('says so when nothing has happened on the board yet', () => {
    cy.openBoard({ columns: ['Backlog'], rows: ['Default Row'] });

    openActivity();

    cy.get('.activity-entry').should('not.exist');
    cy.get('.page-empty').should('be.visible');
  });

  it('lists the cards that were created, under today', () => {
    cy.openBoard({ columns: ['Backlog'], rows: ['Default Row'], tasks: ['First card', 'Second card'] });

    openActivity();

    cy.get('.activity-entry.activity-created').should('have.length', 2);
    cy.contains('.activity-entry.activity-created', 'First card').should('exist');
    cy.contains('.activity-entry.activity-created', 'Second card').should('exist');
    cy.get('.activity-day-label').should('have.length', 1);
  });

  it('records completing a card', () => {
    cy.openBoard({ columns: ['Backlog'], rows: ['Default Row'], tasks: ['Finish me'] });

    cy.contains('.task', 'Finish me').find('.task-complete-checkbox').check();
    cy.contains('.task', 'Finish me').find('.task-complete-checkbox').should('be.checked');

    openActivity();

    cy.contains('.activity-entry.activity-completed', 'Finish me').should('exist');
  });
});
