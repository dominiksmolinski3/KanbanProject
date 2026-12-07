afterEach(() => {
  cy.resetBoard();
});

const openComments = (title) => {
  cy.openBoard({ columns: ['Backlog'], rows: ['Default Row'], tasks: [title] });
  cy.contains('.task', title).click();
  cy.get('#sheet-tab-comments').click();
  cy.get('.task-comments-section').should('be.visible');
};

const post = (text) => {
  cy.get('.comment-composer .comment-textarea').type(text);
  cy.get('.comment-post-btn').click();
  cy.contains('.comment-item .comment-body', text).should('be.visible');
};

describe('Task comments', () => {
  it('posts a comment and clears the composer', () => {
    openComments('Commented Task');
    cy.get('.comments-empty').should('exist');
    cy.get('.comment-post-btn').should('be.disabled');

    post('First comment');

    cy.get('.comment-item').should('have.length', 1);
    cy.get('.comment-composer .comment-textarea').should('have.value', '');
    cy.get('.comments-empty').should('not.exist');
  });

  it('edits a comment and marks it as edited', () => {
    openComments('Edited Task');
    post('Before the edit');

    cy.contains('.comment-item', 'Before the edit').find('.comment-action-btn').first().click();
    cy.get('.comment-edit-form .comment-textarea').clear().type('After the edit');
    cy.get('.comment-edit-form .comment-post-btn').click();

    cy.contains('.comment-item', 'After the edit').find('.comment-edited').should('exist');
    cy.contains('.comment-body', 'Before the edit').should('not.exist');
  });

  it('keeps the comment when deletion is cancelled and removes it when confirmed', () => {
    openComments('Deleted Task');
    post('Delete me');

    cy.contains('.comment-item', 'Delete me').find('.comment-action-btn.danger').should('not.exist');
    cy.contains('.comment-item', 'Delete me').find('.comment-action-btn').last().click();
    cy.get('.comment-confirm').should('be.visible');
    cy.contains('.comment-item', 'Delete me').find('.comment-action-btn').last().click();
    cy.contains('.comment-body', 'Delete me').should('exist');

    cy.contains('.comment-item', 'Delete me').find('.comment-action-btn').last().click();
    cy.get('.comment-action-btn.danger').click();
    cy.contains('.comment-body', 'Delete me').should('not.exist');
    cy.get('.comments-empty').should('exist');
  });

  it('keeps a comment after the panel is closed and reopened', () => {
    openComments('Reopened Task');
    post('Still here');

    cy.get('.close-panel-btn').click();
    cy.contains('.task', 'Reopened Task').click();
    cy.get('#sheet-tab-comments').click();

    cy.contains('.comment-item .comment-body', 'Still here').should('be.visible');
  });
});
