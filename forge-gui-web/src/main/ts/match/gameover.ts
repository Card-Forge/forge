// The end of a game. Each loser's portrait breaks, then the result is shown with the buttons for what comes next

import { game, isLocal, players, type Model } from '../model';
import { cssUrl, playerAvatarUrl } from '../avatarsleeves';
import { canShatter, shatter } from './shatter';
import { byId, make, q } from '../dom';
import { t } from '../text';
import type { Actions } from '../actions';
import { campaigns } from '../campaigns';
import { announcedInMatch } from '../limited/tourney';
import { beatLine, hasYou, nameOf, YOU } from '../limited/tourneyview';
import type { GameView, PlayerView, TournamentView } from '../protocol';

/** Players whose portrait has broken this game, so each breaks once. Null until the table is first drawn. */
let broken: Set<number> | null = null;
/** False while a portrait that breaks at the end of the game has not yet reached the point where the title is shown. */
let titleReady = true;
let finalRunning = false;
/** The longest the result waits for a breaking portrait. A slow machine draws its frames too far apart to keep the break's pace. */
const TITLE_LIMIT_MS = 6000;

export function resetGameOver(): void {
  broken = null;
  titleReady = true;
  finalRunning = false;
  byId('match').classList.remove('ending');
  // A portrait still breaking would stay over the page the player goes to next
  for (const layer of document.querySelectorAll('.shatter-layer')) layer.remove();
  const over = byId('game-over');
  over.hidden = true;
  over.replaceChildren();
}

/** Breaks the portrait of each player who has just lost. Losses already present when the table is first drawn count as broken. */
export function noticeLosses(model: Model, actions: Actions): void {
  const lost = players(model).filter(p => p.HasLost);
  if (!broken) {
    broken = new Set(lost.map(p => p.$key));
    return;
  }
  const fresh = lost.filter(p => !broken!.has(p.$key));
  if (!fresh.length) return;
  fresh.forEach(p => broken!.add(p.$key));
  // The loss and the end of the game can arrive one message apart, so the ending is decided a moment later
  titleReady = false;
  window.setTimeout(() => breakPortraits(model, fresh, actions), 120);
}

function breakPortraits(model: Model, losers: PlayerView[], actions: Actions): void {
  const g = game(model);
  const final = !!g?.GameOver;
  let released = false;
  const release = () => {
    if (released) return;
    released = true;
    titleReady = true;
    const now = game(model);
    if (now) renderGameOver(model, now, actions);
  };
  const seated = losers
    .map(p => ({ p, avatar: document.querySelector<HTMLElement>(`.seat[data-player="${p.$key}"] .avatar`) }))
    .filter(s => s.avatar && s.avatar.offsetWidth);
  if (!canShatter() || !seated.length) {
    release();
    return;
  }
  const centre = pageCentre();
  seated.forEach(({ p, avatar }, i) => {
    const centreStage = final && i === 0;
    const run = shatter({
      from: avatar!.getBoundingClientRect(), image: playerAvatarUrl(p), final: centreStage, centre,
      onTitle: centreStage ? release : undefined,
    });
    if (centreStage) {
      finalRunning = true;
      const match = byId('match');
      match.style.setProperty('--end-x', centre.x + 'px');
      match.style.setProperty('--end-y', centre.y + 'px');
      match.classList.add('ending');
      // If the portrait does not load, nothing has shown yet, so the result is not held back
      run.catch(release);
      window.setTimeout(release, TITLE_LIMIT_MS);
    } else {
      run.catch(() => {});
    }
  });
  if (!final) release();
}

/** The middle of the window, not of the board. A breaking portrait ends there, where the result then shows the winner's face. */
function pageCentre(): { x: number; y: number } {
  return { x: window.innerWidth / 2, y: window.innerHeight / 2 };
}

/** Draws each player's games won in the match: their portrait, name and count. The match's winner is shown in gold. */
function drawTally(root: HTMLElement, everyone: PlayerView[], wins: (p: PlayerView) => number | undefined,
  champion: PlayerView | undefined): void {
  const counted = everyone.filter(p => wins(p) !== undefined);
  root.hidden = counted.length === 0;
  for (const p of counted) {
    const row = make('div', p === champion ? 'tally-player champion' : 'tally-player');
    row.innerHTML = '<span class="tally-face"></span><span class="tally-name"></span><b class="tally-won"></b>';
    q(row, '.tally-face').style.backgroundImage = cssUrl(playerAvatarUrl(p));
    q(row, '.tally-name').textContent = p.Name ?? '';
    const n = wins(p) ?? 0;
    q(row, '.tally-won').textContent = String(n);
    row.title = t(n === 1 ? 'lblWebBoardOneGameWon' : 'lblWebBoardGamesWon', n);
    root.append(row);
  }
}

const WIN_MOTES = 16;

/** Shows the final board under a button that brings the result back, or the result again */
function view(board: boolean): void {
  byId('game-over').classList.toggle('viewing', board);
  byId('match').classList.toggle('ending', !board);
}

/** Brings the result back after the player chose to view the battlefield. The result has the buttons that leave the match */
export const showResult = (): void => view(false);

const yourLast = (view: TournamentView) => view.log.filter(l => hasYou(l) && l.kind === 'RESULT' && l.decided !== 'BYE').pop();

/** How far the player is through their tournament: their last match's round, whether their side won it, and their record. Null before their first result. */
function yourProgress(view: TournamentView): { won: boolean; round: number; rounds: number; wins: number; losses: number } | null {
  const last = yourLast(view);
  const you = view.standings.find(s => s.entrant === YOU);
  return last && you ? { won: last.players[last.winner] === YOU, round: last.round, rounds: view.rounds, wins: you.wins - you.byes, losses: you.losses } : null;
}

/** What the end screen says when the player's match won them the tournament or eliminated them. Null when the tournament goes on for them. */
function yourFate(view: TournamentView): { stage: string; word: string; sub: string } | null {
  if (view.over && view.champion === YOU) {
    return { stage: t('lblWebTourneyOver'), word: t('lblWebTourneyChampionCol'), sub: t('lblWebTourneyChampion', nameOf(view, YOU)) };
  }
  const last = yourLast(view);
  return last && view.entrants[YOU]?.out
    ? { stage: t('lblWebTourneyYourMatch', last.round), word: t('lblWebTourneyEliminated'), sub: beatLine(view, last) } : null;
}

/** Shows the result once the losing portrait has broken. It is drawn once per ending, so its fade-in plays only once. */
export function renderGameOver(model: Model, g: GameView, actions: Actions): void {
  const root = byId('game-over');
  const show = model.gameOver && titleReady;
  // While the player looks at the final board, the ending effect is removed. A button shows the result again
  byId('match').classList.toggle('ending', (show || finalRunning) && !root.classList.contains('viewing'));
  if (!show) {
    if (!root.hidden) {
      root.hidden = true;
      root.classList.remove('viewing');
      root.replaceChildren();
    }
    return;
  }
  // The match's score, and a tournament match's result, arrive after the game's end. So a panel drawn before they arrive is drawn again
  const tourney = model.tourney?.inMatch ? model.tourney.view : null;
  // A campaign's mode decides how its match ends. The panel waits until the mode has answered
  const ending = campaigns()?.ending(model, actions) ?? null;
  if (ending && ending.key === null) return;
  const drawnFor = `${tourney?.log.length ?? ''}/${ending?.key ?? ''}/${model.matchScore.map(s => `${s.player.ref}:${s.won}`).join(',')}`;
  if (!root.hidden && root.dataset.drawnFor === drawnFor) return;
  root.dataset.drawnFor = drawnFor;
  root.hidden = false;
  const matchOver = !!g.MatchOver;
  const everyone = players(model);
  // A puzzle can rename its opponent on the board only, and the result then has a name that no player has
  const winner = g.WinningPlayerName ? everyone.find(p => p.Name === g.WinningPlayerName) ?? everyone.find(p => !p.HasLost) : undefined;
  const losers = everyone.filter(p => p.HasLost);
  const seated = everyone.some(p => isLocal(model, p));
  const won = !!winner && isLocal(model, winner);
  const outcome = !winner ? 'draw' : !seated ? 'watched' : won ? 'win' : 'lose';
  // In a match of several games, a game is won or lost, and only the match is a victory or a defeat
  const games = g.NumGamesInMatch ?? 1;
  const inMatch = games > 1;
  const midMatch = inMatch && !matchOver;
  const fate = tourney && matchOver && !model.spectating ? yourFate(tourney) : null;
  if (fate) announcedInMatch(model.tourney!.id);
  const word = fate?.word ?? t(midMatch
    ? ({ draw: 'lblWebBoardDraw', watched: 'lblWebBoardGameOver', win: 'lblWebBoardGameWon', lose: 'lblWebBoardGameLost' } as const)[outcome]
    : ({ draw: 'lblWebBoardDraw', watched: 'lblWebBoardGameOver', win: 'lblWebBoardVictory', lose: 'lblWebBoardDefeat' } as const)[outcome]);
  const wins = (p: PlayerView) => model.matchScore.find(s => s.player.ref === p.$key)?.won;
  // With two players the match score is the winner's wins then the other player's, as a score is usually said
  const score = winner && everyone.length === 2 && wins(winner) !== undefined
    ? [wins(winner) ?? 0, wins(everyone.find(p => p !== winner) as PlayerView) ?? 0] : null;
  // The count of games played is taken when the game starts, so it does not include this game
  const gameNumber = (g.NumPlayedGamesInMatch ?? 0) + 1;
  const sub = !winner ? t('lblWebBoardNobodyWins')
    : midMatch ? (won ? t('lblWebBoardYouWinGame', gameNumber) : t('lblWebBoardPlayerWinsGame', winner.Name ?? '', gameNumber))
    : inMatch && score ? (won ? t('lblWebBoardYouWinMatchScore', score[0], score[1])
      : t('lblWebBoardPlayerWinsMatchScore', winner.Name ?? '', score[0], score[1]))
    : inMatch ? (won ? t('lblWebBoardYouWinMatch') : t('lblWebBoardPlayerWinsMatch', winner.Name ?? ''))
    : won && everyone.length === 2 && losers.length === 1 ? t('lblWebBoardPlayerHasLost', losers[0].Name ?? '')
    : won ? t('lblWebBoardLastOneStanding')
    : t('lblWebBoardPlayerWins', winner.Name ?? '');
  root.innerHTML = '<div class="panel"><p class="stage"></p><div class="face-wrap"><div class="face"></div></div><p class="word"></p><div class="rule"></div><p class="sub"></p>'
    + '<div class="tally"></div><div class="actions"></div></div>'
    + '<div class="to-result"><span class="bar-word"></span><span class="bar-rule"></span><span class="bar-stage"></span><button class="primary"></button></div>';
  const stage = q(root, '.stage');
  stage.hidden = !inMatch && !fate;
  stage.textContent = fate?.stage ?? (matchOver ? t('lblWebBoardMatchOverBestOf', games) : t('lblWebBoardGameBestOf', gameNumber, games));
  drawTally(q(root, '.tally'), inMatch ? everyone : [], wins, matchOver ? winner : undefined);
  const bar = q(root, '.to-result');
  bar.classList.add(outcome);
  q(bar, '.bar-word').textContent = word;
  q(bar, '.bar-stage').textContent = inMatch || fate ? stage.textContent : '';
  const back = q(bar, 'button');
  back.textContent = t('lblWebBoardShowResult');
  back.onclick = () => view(false);
  const panel = q(root, '.panel');
  panel.classList.add(outcome);
  const face = q(root, '.face');
  // Your own win shows light behind the portrait. The rays stay, and the motes rise past it once
  if (outcome === 'win') {
    face.before(make('span', 'win-rays'), ...Array.from({ length: WIN_MOTES }, (_, i) => {
      const mote = make('span', 'win-mote');
      mote.style.setProperty('--at', `${(i * 83) % 300 - 150}px`);
      mote.style.setProperty('--drift', `${(i * 53) % 50 - 25}px`);
      mote.style.setProperty('--wait', `${(0.35 + i * 0.16).toFixed(2)}s`);
      return mote;
    }));
  }
  if (winner) face.style.backgroundImage = cssUrl(playerAvatarUrl(winner));
  face.hidden = !winner;
  q(root, '.word').textContent = word;
  const progress = tourney && matchOver && !model.spectating ? yourProgress(tourney) : null;
  q(root, '.sub').textContent = fate ? fate.sub : progress ? t('lblWebBoardGauntletResult', sub, progress.round, progress.rounds, progress.wins, progress.losses)
    : ending?.line ?? sub;
  if (ending?.detail) {
    const detail = make('p', 'stage');
    detail.textContent = ending.detail;
    q(root, '.sub').after(detail);
  }
  const buttons = q(root, '.actions');
  const add = (label: string, primary: boolean, onClick: () => void, disabled?: string, confirm?: string) => {
    const b = document.createElement('button');
    b.textContent = label;
    if (primary) b.className = 'primary';
    b.onclick = confirm ? () => ask(confirm, label, onClick) : onClick;
    if (disabled) {
      b.disabled = true;
      b.title = disabled;
    }
    buttons.append(b);
  };
  /** Asks a question in place of the buttons. Cancel brings them back. */
  const ask = (question: string, label: string, yes: () => void) => {
    const shown = [...buttons.children];
    const text = make('p', 'ask');
    text.textContent = question;
    buttons.replaceChildren(text);
    add(t('lblCancel'), true, () => buttons.replaceChildren(...shown));
    add(label, false, yes);
  };
  // The player can view the battlefield whatever buttons the campaign offers
  if (ending) {
    ending.buttons({ add, view: () => view(true) });
    return;
  }
  // A puzzle is one fixed game, so it is tried again or left
  if (model.puzzle) {
    add(t('lblRestartPuzzle'), !won, () => actions.restartGame());
    add(t('lblReconnectViewBattlefield'), false, () => view(true));
    add(t('lblQuitPuzzle'), won, () => actions.leave());
    return;
  }
  // Leaving a tournament match before it is over loses it
  if (tourney) {
    // Nothing else holds up a gauntlet, so its next match can start from here
    const onward = progress && tourney.settings.structure === 'GAUNTLET' && !tourney.over;
    if (onward) add(progress.won ? t('lblWebBoardNextRound', tourney.round, tourney.rounds) : t('btnRestartRound'), true, () => actions.tourneyNext());
    if (matchOver) add(t('lblWebTourneyBackTo'), !onward, () => actions.leave());
    else add(t('btnNextGame'), true, () => actions.nextGame());
    add(t('lblReconnectViewBattlefield'), false, () => view(true));
    if (!matchOver) add(t('btnQuitMatch'), false, () => { actions.quitMatch(); actions.leave(); });
    return;
  }
  if (!matchOver) add(t('btnNextGame'), true, () => actions.nextGame());
  add(t('lblReconnectViewBattlefield'), false, () => view(true));
  add(t(matchOver ? 'lblWebBoardReturnToLobby' : 'btnQuitMatch'), matchOver, () => {
    if (!matchOver) actions.quitMatch();
    actions.leave();
  });
}
