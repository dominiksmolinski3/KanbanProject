afterEach(() => {
  cy.resetBoard();
});

const openSearch = () => {
  cy.openBoard({
    columns: ['Backlog', 'Done'],
    rows: ['Default Row'],
    tasks: ['Alpha invoice', 'Beta invoice', 'Gamma report'],
  });
  cy.get('[data-testid="open-task-search"]').click();
  cy.get('[data-testid="task-search"]').should('be.visible');
};

const search = (term) => cy.get('[data-testid="task-search-term"]').clear().type(term);

describe('Task search', () => {
  it('finds the cards whose title matches the term', () => {
    openSearch();

    search('invoice');

    cy.get('.task-search-result').should('have.length', 2);
    cy.contains('.task-search-result-title', 'Alpha invoice').should('exist');
    cy.contains('.task-search-result-title', 'Beta invoice').should('exist');
    cy.contains('.task-search-result-title', 'Gamma report').should('not.exist');
  });

  it('shows where a result sits on the board', () => {
    openSearch();

    search('Gamma');

    cy.contains('.task-search-result', 'Gamma report').find('.task-search-result-cell').should('contain', 'Backlog');
  });

  it('says so when nothing matches and clears the filters', () => {
    openSearch();

    search('no such card');

    cy.get('.task-search-empty').should('be.visible');
    cy.get('.task-search-result').should('not.exist');

    cy.get('.task-search-clear').click();
    cy.get('[data-testid="task-search-term"]').should('have.value', '');
    cy.get('.task-search-empty').should('not.exist');
  });

  it('highlights the card on the board when a result is shown there', () => {
    openSearch();

    search('Beta');
    cy.contains('.task-search-result', 'Beta invoice').find('.task-search-locate').click();

    cy.contains('.task', 'Beta invoice').should('have.class', 'task-search-hit');
  });

  it('closes the panel and offers the toggle again', () => {
    openSearch();

    cy.get('.task-search-close').click();

    cy.get('[data-testid="task-search"]').should('not.exist');
    cy.get('[data-testid="open-task-search"]').should('be.visible');
  });
});
