// @vitest-environment happy-dom
// How cards move on the match board. Each test shows a table, changes it, and checks which cards flew. See cardtable.ts for how to write one
// After every test, no copy of a card made for a flight may be left on the page
// Exact times and easing are left out, so they can be tuned freely

import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import {
  cancelCast, changeTable, copiesOnPage, countOf, firstPlayerShown, fizzled, flightTimes, gameStarts, moved, newGame, NOTHING_FLEW,
  positionOf, resolved, showTable, wait,
} from './cardtable';

beforeEach(newGame);

afterEach(() => {
  wait();
  expect(copiesOnPage(), 'copies of cards left on the page').toEqual([]);
});

describe('a card that changed place', () => {
  // The basic rule, for four cards that change zone in the same update
  it('flies from its old place to its new one', () => {
    showTable({
      'my hand': ['Forest'],
      'my library': ['Bolt'],
      'my graveyard': ['Zombie'],
      'opponent board': ['Giant'],
    });

    const flights = changeTable(
      { 'my board': ['Forest', 'Zombie'], 'my hand': ['Bolt'], 'opponent hand': ['Giant'] },
      moved('Forest', 'my hand > my board'),
      moved('Bolt', 'my library > my hand'),
      moved('Zombie', 'my graveyard > my board'),
      moved('Giant', 'opponent board > opponent hand'),
    );

    expect(flights).toEqual({
      Forest: 'my hand > my board',
      Bolt: 'my library > my hand',
      Zombie: 'my graveyard > my board',
      Giant: 'opponent board > opponent hand',
    });
  });

  // Forge sends no event when a card changes controller, so the page has to notice that it is on the other side
  it('crosses the board when you gain control of it', () => {
    showTable({ 'opponent board': ['Giant'] });

    const flights = changeTable({ 'my board': ['Giant'] });

    expect(flights).toEqual({ Giant: 'opponent board > my board' });
  });

  // The card stays in the graveyard and is also shown beside your hand, so you see where the new card in your hand came from
  it('flies out of the graveyard it is in when you may play it from there', () => {
    showTable({ 'opponent graveyard': ['Zombie'] });

    const flights = changeTable({ 'opponent graveyard': ['Zombie'], playableFromThere: ['Zombie'] });

    expect(flights).toEqual({ Zombie: 'opponent graveyard > my hand' });
  });

  // Only the top card of a graveyard is shown, so the page has to work out whose graveyard this one is in
  it('flies out of the graveyard of its owner when it is under the top card', () => {
    showTable({ 'opponent graveyard': ['Zombie', 'Giant'] });

    const flights = changeTable({ 'opponent graveyard': ['Zombie', 'Giant'], playableFromThere: ['Zombie'] });

    expect(flights).toEqual({ Zombie: 'opponent graveyard > my hand' });
  });

  // The cards that stay in the hand slide to their new positions. They do not jump there
  it('closes the gap when the card beside it leaves the hand', () => {
    showTable({ 'my hand': ['Forest', 'Shock'] });

    const flights = changeTable({ 'my hand': ['Shock'], 'my board': ['Forest'] }, moved('Forest', 'my hand > my board'));

    expect(flights).toEqual({ Forest: 'my hand > my board', Shock: 'slid within my hand' });
  });

  // The ability on the stack shows the same card, so the page could take the stack for the place the card went to
  it('burns up where it is when it dies, also with its own ability on the stack', () => {
    showTable({ 'my board': ['Bear'] });

    const flights = changeTable({ 'my graveyard': ['Bear'], abilitiesOnStack: ['Bear'] }, moved('Bear', 'my board > my graveyard'));

    expect(flights).toEqual({ Bear: 'destroyed on my board', "Bear's ability": 'my board > stack' });
  });

  // Exile has an effect of its own, but the permanent does not fly to the pile in either case
  it('comes apart where it is when it is exiled', () => {
    showTable({ 'my board': ['Bear'] });

    const flights = changeTable({ 'my exile': ['Bear'] }, moved('Bear', 'my board > my exile'));

    expect(flights).toEqual({ Bear: 'exiled on my board' });
  });

  // Both trips happen in one update, so the page must not skip them because the card ends where it began
  it('flies away and back when it is exiled and returned at once', () => {
    showTable({ 'my board': ['Bear'] });

    const flights = changeTable({ 'my board': ['Bear'] }, moved('Bear', 'my board > my exile'), moved('Bear', 'my exile > my board'));

    expect(flights).toEqual({ Bear: 'my board > my exile, then my exile > my board' });
  });

  // The library does not show what the card is, so a card back flies
  it('flies face down when it is milled', () => {
    showTable({ 'my library': ['Bear'] });

    const flights = changeTable({ 'my graveyard': ['Bear'] }, moved('Bear', 'my library > my graveyard'));

    expect(flights).toEqual({ 'a face-down card': 'my library > my graveyard' });
  });
});

describe('several cards at once', () => {
  // Forge can report the draws in any order, but the cards fill the hand from left to right
  it('start one after another from the left when they are drawn', () => {
    showTable({ 'my library': ['Bear', 'Forest', 'Shock'] });

    changeTable(
      { 'my hand': ['Bear', 'Forest', 'Shock'] },
      moved('Shock', 'my library > my hand'),
      moved('Bear', 'my library > my hand'),
      moved('Forest', 'my library > my hand'),
    );

    const [bear, forest, shock] = ['Bear', 'Forest', 'Shock'].map(card => flightTimes(card)[0]);
    expect(forest.start).toBeGreaterThan(bear.start);
    expect(shock.start).toBeGreaterThan(forest.start);
  });

  // They leave the way a hand is dealt, but from the other end
  it('leave one after another from the right when they are discarded', () => {
    showTable({ 'my hand': ['Bear', 'Shock'] });

    const flights = changeTable(
      { 'my graveyard': ['Bear', 'Shock'] },
      moved('Bear', 'my hand > my graveyard'),
      moved('Shock', 'my hand > my graveyard'),
    );

    expect(flights).toEqual({ Bear: 'my hand > my graveyard', Shock: 'my hand > my graveyard' });
    expect(flightTimes('Bear')[0].start).toBeGreaterThan(flightTimes('Shock')[0].start);
  });

  // The hand is drawn while the page shows who goes first, and its cards wait hidden until that is over
  it('are dealt as the opening hand only after the page has shown who goes first', () => {
    const openingHand = { 'my hand': ['Forest', 'Bear'], beforeFirstTurn: true };
    showTable({ 'my library': ['Forest', 'Bear'], beforeFirstTurn: true });

    const whileShown = changeTable(openingHand, gameStarts('opponent'), moved('Forest', 'my library > my hand'), moved('Bear', 'my library > my hand'));
    wait();
    firstPlayerShown();
    const afterwards = changeTable(openingHand);

    expect(whileShown).toEqual(NOTHING_FLEW);
    expect(afterwards).toEqual({ Forest: 'my library > my hand', Bear: 'my library > my hand' });
  });

  // The old hand is gone before the new one arrives, also for a card that is shuffled away and drawn again, here Bear
  it('all leave the hand before the new ones come, in a mulligan', () => {
    showTable({ 'my hand': ['Bear', 'Shock'], 'my library': ['Forest'] });

    const flights = changeTable(
      { 'my hand': ['Bear', 'Forest'], 'my library': ['Shock'] },
      moved('Bear', 'my hand > my library'),
      moved('Shock', 'my hand > my library'),
      moved('Bear', 'my library > my hand'),
      moved('Forest', 'my library > my hand'),
    );

    expect(flights).toMatchObject({ Shock: 'my hand > my library', Forest: 'my library > my hand' });
    const [bearLeaves, bearReturns] = flightTimes('Bear');
    const [shockLeaves] = flightTimes('Shock');
    const [forestComes] = flightTimes('Forest');
    const lastLeft = Math.max(bearLeaves.end, shockLeaves.end);
    expect(bearReturns.start).toBeGreaterThanOrEqual(lastLeft);
    expect(forestComes.start).toBeGreaterThanOrEqual(lastLeft);
  });
});

describe('a card that should not fly', () => {
  // The page shows the same spell twice, and must not take the place of one for the place of the other
  it('keeps still when its prepared spell is shown both on the board and beside the hand', () => {
    const preparedBolt = { preparedSpells: { Adept: 'Bolt' }, 'my exile': ['Bolt'], playableFromThere: ['Bolt'] };
    showTable({ 'my board': ['Adept'], ...preparedBolt });

    const flights = changeTable({ 'my board': ['Adept', 'Bear'], ...preparedBolt });

    expect(flights).toEqual(NOTHING_FLEW);
  });

  // The board is redrawn whenever something changes, also while a card is flying. The flight goes on from where it was
  it('does not start its flight again when the board is redrawn', () => {
    showTable({ 'my hand': ['Forest'], 'my board': ['Bear'] });
    changeTable({ 'my board': ['Bear', 'Forest'] }, moved('Forest', 'my hand > my board'));
    wait(flightTimes('Forest')[0].end / 2);
    const partWay = positionOf('Forest');

    const flights = changeTable({ 'my board': ['Bear', 'Forest'], tapped: ['Bear'] });

    expect(flights).toEqual(NOTHING_FLEW);
    expect(positionOf('Forest')).toEqual(partWay);
    wait();
    expect(positionOf('Forest')).not.toEqual(partWay);
  });

  // Forge uses the same card numbers again in a new game, so the page could take a new card for an old one
  it('does not fly from the place it had in the last game', () => {
    showTable({ 'my board': ['Bear', 'Forest'] });

    newGame();
    const flights = changeTable({ 'opponent board': ['Bear'], 'my hand': ['Forest'] });

    expect(flights).toEqual(NOTHING_FLEW);
  });

  // A token was not anywhere before, so there is no place for it to fly from. It grows where it is
  it('does not fly in when it is a new token', () => {
    showTable({ 'my board': ['Bear'] });

    const flights = changeTable({ 'my board': ['Bear', 'Goblin'] }, moved('Goblin', 'nowhere > my board'));

    expect(flights).toEqual(NOTHING_FLEW);
  });

  // Your opponent's hand is only an icon, which swells when they draw. A flying card would be one you may not see
  it('stays hidden when your opponent draws it', () => {
    showTable({ 'opponent library': ['Shock'] });

    const flights = changeTable({ 'opponent hand': ['Shock'] }, moved('Shock', 'opponent library > opponent hand'));

    expect(flights).toEqual(NOTHING_FLEW);
  });
});

describe('a spell', () => {
  // The spell flies when you cast it. Paying for it must not make it fly a second time
  it('flies to the stack to wait while you pay, and stays there once you have paid', () => {
    showTable({ 'my hand': ['Bear'] });

    const whenCast = changeTable({ payingFor: 'Bear' }, moved('Bear', 'my hand > stack'));
    wait();
    const whenPaid = changeTable({ stack: ['Bear'] });

    expect(whenCast).toEqual({ Bear: 'my hand > stack' });
    expect(whenPaid).toEqual(NOTHING_FLEW);
  });

  // The page shows the spell on the stack before Forge does, and must not leave its own copy beside Forge's
  it('is on the stack once, also when you pay at once', () => {
    showTable({ 'my hand': ['Bear'] });

    changeTable({ payingFor: 'Bear' }, moved('Bear', 'my hand > stack'));
    changeTable({ stack: ['Bear'] });

    expect(countOf('stack')).toBe(1);
  });

  // You are not shown that your opponent is paying, so the spell flies when it is on the stack
  it('flies to the stack only once it is paid for, when your opponent casts it', () => {
    showTable({ 'opponent hand': ['Shock'] });

    const whenCast = changeTable({ opponentPayingFor: 'Shock' }, moved('Shock', 'opponent hand > stack'));
    const whenPaid = changeTable({ stack: ['Shock'] });

    expect(whenCast).toEqual(NOTHING_FLEW);
    expect(whenPaid).toEqual({ Shock: 'opponent hand > stack' });
  });

  // Forge sends no event for a cancelled spell, so the page has to notice that the card is back
  it('flies back to your hand when you cancel it', () => {
    showTable({ 'my hand': ['Bear'] });
    changeTable({ payingFor: 'Bear' }, moved('Bear', 'my hand > stack'));
    wait();

    const flights = cancelCast({ 'my hand': ['Bear'] });

    expect(flights).toEqual({ Bear: 'stack > my hand' });
  });

  // A commander you may cast is shown in the command zone and beside your hand, so the page could fly it from the wrong place
  it('flies back from the stack when you cancel your commander, not from the command zone', () => {
    const inCommandZone = { commander: 'Atraxa', 'my command zone': ['Atraxa'], playableFromThere: ['Atraxa'] };
    showTable(inCommandZone);
    changeTable({ commander: 'Atraxa', payingFor: 'Atraxa' }, moved('Atraxa', 'my command zone > stack'));
    wait();

    const flights = cancelCast(inCommandZone);

    expect(flights).toEqual({ Atraxa: 'stack > my hand' });
  });

  // One spell goes to the graveyard and the other becomes a creature on the board
  it('flies from the stack to where it goes when it resolves', () => {
    showTable({ stack: ['Shock', 'Elf'] });

    const flights = changeTable(
      { 'my graveyard': ['Shock'], 'my board': ['Elf'] },
      resolved('Shock'),
      moved('Shock', 'stack > my graveyard'),
      resolved('Elf'),
      moved('Elf', 'stack > my board'),
    );

    expect(flights).toEqual({ Shock: 'stack > my graveyard', Elf: 'stack > my board' });
  });

  // A spell that fizzles comes apart on the stack instead
  it('does not fly to the graveyard when it fizzles', () => {
    showTable({ stack: ['Shock'] });

    const flights = changeTable({ 'my graveyard': ['Shock'] }, fizzled('Shock'), moved('Shock', 'stack > my graveyard'));

    expect(flights).toEqual(NOTHING_FLEW);
  });
});

describe('a pile of the same card', () => {
  // Only the new copy flies. The copies that were in the pile already do not move with it
  it('keeps still while another copy joins it', () => {
    showTable({ 'my hand': ['Forest 3'], 'my board': ['Forest 1', 'Forest 2'] });

    const flights = changeTable({ 'my board': ['Forest 1', 'Forest 2', 'Forest 3'] }, moved('Forest 3', 'my hand > my board'));

    expect(flights).toEqual({ 'Forest 3': 'my hand > my board' });
  });

  // Forest 2 is under the top card, so the page has to know that it was in the pile
  it('lets a tapped copy slide out from under it', () => {
    const forests = ['Forest 1', 'Forest 2', 'Forest 3'];
    showTable({ 'my board': forests });

    const flights = changeTable({ 'my board': forests, tapped: ['Forest 2'] });

    expect(flights).toEqual({ 'Forest 2': 'slid within my board' });
  });

  // The pile then shows one card for all three, so a copy of Forest 2 has to make the trip
  it('takes a copy back when it untaps', () => {
    const forests = ['Forest 1', 'Forest 2', 'Forest 3'];
    showTable({ 'my board': forests, tapped: ['Forest 2'] });

    const flights = changeTable({ 'my board': forests });

    expect(flights).toEqual({ 'Forest 2': 'slid within my board' });
  });

  // The token grows on the pile as a copy, which the check after every test expects to be gone
  it('does not fly when a new token joins it', () => {
    showTable({ 'my board': ['Goblin 1', 'Goblin 2'] });

    const flights = changeTable({ 'my board': ['Goblin 1', 'Goblin 2', 'Goblin 3'] }, moved('Goblin 3', 'nowhere > my board'));

    expect(flights).toEqual(NOTHING_FLEW);
  });
});

describe('the number of cards in a zone', () => {
  // A number that changed at once would count a card that you can still see on its way
  it('goes up only when the card gets there', () => {
    showTable({ 'my hand': ['Bear'], 'my graveyard': ['Zombie'] });

    changeTable({ 'my graveyard': ['Zombie', 'Bear'] }, moved('Bear', 'my hand > my graveyard'));

    expect(countOf('my graveyard')).toBe(1);
    wait();
    expect(countOf('my graveyard')).toBe(2);
  });

  // Forge says that the token moved to the graveyard, but it is not there afterwards
  it('does not go up for a token that dies', () => {
    showTable({ 'my board': ['Goblin'], 'my graveyard': ['Zombie'] });

    const flights = changeTable({ 'my graveyard': ['Zombie'], goneTokens: ['Goblin'] }, moved('Goblin', 'my board > my graveyard'));

    expect(flights).toEqual({ Goblin: 'destroyed on my board' });
    expect(countOf('my graveyard')).toBe(1);
  });
});
